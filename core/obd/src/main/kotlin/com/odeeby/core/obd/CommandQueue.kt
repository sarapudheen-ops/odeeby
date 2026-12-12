package com.odeeby.core.obd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A single-use command. A cancelled caller abandons it, not the prompt on the wire. */
class AdapterCommand(
    val text: String,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val label: String = text,
) {
    internal val result = CompletableDeferred<CommandResult>()

    @Volatile
    private var caller: Job? = null

    internal val abandoned: Boolean get() = caller?.isCancelled == true

    suspend fun await(): CommandResult {
        caller = currentCoroutineContext()[Job]
        return result.await()
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 2_000L
        const val LONG_TIMEOUT_MS = 10_000L
    }
}

data class CommandResult(
    val command: String,
    val lines: List<String>,
    val elapsedMs: Long,
    val timedOut: Boolean,
    val cancelled: Boolean,
    val error: String? = null,
) {
    val completed: Boolean get() = !timedOut && !cancelled && error == null

    /** Remove command echo, not data. Keep [lines] verbatim for raw evidence. */
    val reply: List<String> get() = lines.filterNot { it.isBlank() || it.trim().equals(command, ignoreCase = true) }

    /** Informational adapter data, not an acknowledgement or a status line. */
    val hasResponse: Boolean get() = completed && reply.any { ResponseAssembler.statusWord(it) == null }

    val firstLine: String get() = reply.firstOrNull()?.trim().orEmpty()

    /** A setting or measurement cannot be proven by just the first of several lines. */
    internal val singleData: String? get() = reply.singleOrNull()?.trim()?.takeIf { completed && ResponseAssembler.statusWord(it) == null }

    val unsupported: Boolean get() = reply.any { it.trim() == "?" }

    val acknowledged: Boolean get() = completed && reply.singleOrNull()?.trim().equals("OK", ignoreCase = true)
}

/**
 * One reader, one writer and one prompt per exchange. The timer starts on
 * submission, not on completion of the write. A cancelled caller never sends
 * a queued request; for a request already sent, the pump still consumes its
 * prompt. If that boundary is lost we retire the link, even for a repeat of
 * the same PID. Clearing a string buffer cannot resynchronise an ELM link.
 */
class CommandQueue(
    private val link: AdapterLink,
    private val scope: CoroutineScope,
    private val rawLog: RawLog = RawLog(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Request(val command: AdapterCommand, val timestamp: Long) {
        val startedNanos = System.nanoTime()
        val parser = LineAssembler()
    }

    private val pending = ArrayDeque<Request>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val released = CompletableDeferred<Unit>()
    private var pump: Job? = null
    private var receiver: Job? = null

    @Volatile
    private var active: Request? = null

    @Volatile
    private var closed = false

    val isOpen: Boolean get() = !closed && link.isConnected

    @Synchronized
    fun start() {
        if (closed || pump != null) return
        // Shared flows have no replay. Subscribe before even the first write.
        receiver = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                link.incoming().collect { bytes -> active?.parser?.accept(bytes) }
                stop("Adapter input ended")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                stop(e.message ?: "Adapter input failed")
            }
        }
        if (closed) return
        pump = scope.launch {
            while (wake.receiveCatching().isSuccess) {
                while (true) execute(next() ?: break)
            }
        }.also { job -> job.invokeOnCompletion { stop("Command queue stopped") } }
    }

    @Synchronized
    fun submit(command: AdapterCommand): AdapterCommand {
        val request = Request(command, clock())
        val rejection = when {
            !isOpen -> "Adapter disconnected"
            pending.size >= MAX_PENDING -> "Command queue full"
            command.text.isBlank() || command.text.any { it.code !in 32..126 } -> "Expected one ASCII command"
            else -> null
        }
        if (rejection != null) {
            finish(request, error = rejection)
        } else {
            pending.addLast(request)
            val timer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                delay(command.timeoutMs)
                expire(request)
            }
            command.result.invokeOnCompletion { timer.cancel() }
            wake.trySend(Unit)
        }
        return command
    }

    suspend fun send(text: String, timeoutMs: Long = AdapterCommand.DEFAULT_TIMEOUT_MS): CommandResult {
        currentCoroutineContext().ensureActive()
        return submit(AdapterCommand(text, timeoutMs)).await()
    }

    suspend fun sendTolerant(text: String, timeoutMs: Long = AdapterCommand.DEFAULT_TIMEOUT_MS): CommandResult =
        send(text, timeoutMs)

    @Synchronized
    private fun next(): Request? {
        while (pending.isNotEmpty()) {
            val request = pending.removeFirst()
            if (!request.command.abandoned) {
                active = request
                return request
            }
            finish(request, error = "Cancelled before dispatch")
        }
        return null
    }

    private suspend fun execute(request: Request) {
        try {
            currentCoroutineContext().ensureActive()
            check(isOpen) { "Adapter disconnected" }
            link.write((request.command.text.trim() + "\r").toByteArray(Charsets.US_ASCII))
            val lines = request.parser.awaitPrompt()
            synchronized(this) {
                if (active === request) {
                    active = null
                    finish(request, lines)
                }
            }
        } catch (cancelled: CancellationException) {
            stop("Adapter exchange interrupted")
            throw cancelled
        } catch (e: Exception) {
            stop(e.message ?: "Adapter write failed")
        }
    }

    @Synchronized
    private fun expire(request: Request) {
        when {
            active === request -> stop("Adapter deadline exceeded; reconnect to resume", timedOut = true)
            pending.remove(request) -> finish(request, error = "Deadline exceeded before dispatch", timedOut = true)
        }
    }

    @Synchronized
    fun cancelAll() {
        // Aborting an active write destroys framing. Never resume on that link.
        if (active != null) stop("Exchange cancelled") else drain("Queue cancelled")
    }

    fun close() = stop("Adapter disconnected")

    suspend fun awaitClosed() = released.await()

    @Synchronized
    private fun stop(reason: String, timedOut: Boolean = false) {
        if (closed) return
        closed = true
        wake.close()
        val request = active
        active = null
        if (request != null) finish(request, error = reason, timedOut = timedOut)
        drain(reason)
        pump?.cancel()
        receiver?.cancel()
        // Closing the transport also unblocks a native socket write. This queue
        // owns exactly this link; no later connection can be closed by mistake.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    link.close()
                } catch (e: Exception) {
                    rawLog.add(LogEntry(clock(), "close", emptyList(), 0, e.message ?: "Adapter close failed"))
                } finally {
                    released.complete(Unit)
                }
            }
        }
    }

    private fun drain(reason: String) {
        while (pending.isNotEmpty()) finish(pending.removeFirst(), error = reason)
    }

    private fun finish(request: Request, lines: List<String> = emptyList(), error: String? = null, timedOut: Boolean = false) {
        val command = request.command
        val elapsed = (System.nanoTime() - request.startedNanos) / 1_000_000L
        rawLog.add(LogEntry(request.timestamp, command.text, lines, elapsed, error))
        val cancelled = error != null && !timedOut
        command.result.complete(CommandResult(command.text, lines, elapsed, timedOut, cancelled, error))
    }

    private companion object {
        const val MAX_PENDING = 64
    }
}

/** A single, bounded prompt. A second prompt in the same packet cannot amend it. */
class LineAssembler {
    private val buffer = StringBuilder()
    private val response = CompletableDeferred<List<String>>()

    fun accept(bytes: ByteArray) {
        if (response.isCompleted) return
        for (b in bytes) {
            val char = (b.toInt() and 0xFF).toChar()
            if (char == '>') {
                response.complete(buffer.lines().map { it.trim() }.filter { it.isNotEmpty() })
                return
            }
            check(buffer.length < MAX_RESPONSE_BYTES) { "Adapter response exceeded $MAX_RESPONSE_BYTES bytes" }
            buffer.append(char)
        }
    }

    suspend fun awaitPrompt(): List<String> = response.await()

    private companion object {
        const val MAX_RESPONSE_BYTES = 64 * 1024
    }
}
