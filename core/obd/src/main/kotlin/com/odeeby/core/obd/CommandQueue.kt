package com.odeeby.core.obd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** A command to send to the adapter and the result the caller waits for. */
class AdapterCommand(
    val text: String,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val label: String = text,
) {
    internal val result = CompletableDeferred<CommandResult>()

    suspend fun await(): CommandResult = result.await()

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
) {
    /** True when the adapter answered with any non-empty, non-error line. */
    val hasResponse: Boolean
        get() = lines.any { it.isNotBlank() && ResponseAssembler.statusWord(it) == null }

    val firstLine: String get() = lines.firstOrNull()?.trim().orEmpty()

    /** ELM/STN "?" means the command is not supported; tolerated, not fatal. */
    val unsupported: Boolean get() = lines.any { it.trim() == "?" }

    /**
     * True only when the adapter positively acknowledged a command. Empty
     * replies, `ERROR`, and cancelled writes must not be mistaken for success.
     */
    val acknowledged: Boolean
        get() = !timedOut && !cancelled && !unsupported &&
            lines.any { it.trim().equals("OK", ignoreCase = true) }
}

/**
 * Serial command queue.
 *
 * ELM-compatible adapters accept one command at a time. The queue owns the
 * single writer, enforces a per-command timeout, coalesces the byte stream
 * into prompt-terminated lines, and records every exchange in the [RawLog].
 *
 * Cancellation: [cancelAll] fails all queued and in-flight commands without
 * closing the link. [close] stops the pump.
 *
 * A command that times out leaves the adapter busy: a protocol search with the
 * ignition off can run far longer than the caller waits. Before the next
 * command the queue interrupts the adapter and waits for its prompt, see
 * [resynchronise]. Only an adapter that stays silent even then closes the
 * queue, and [closedState] tells the owner so the link is not shown as live.
 */
class CommandQueue(
    private val link: AdapterLink,
    private val scope: CoroutineScope,
    private val rawLog: RawLog = RawLog(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val queue = Channel<AdapterCommand>(capacity = Channel.UNLIMITED)
    private val writeMutex = Mutex()
    private val parser = LineAssembler()
    private val lifecycleLock = Any()
    private val pending = mutableSetOf<AdapterCommand>()
    private var pumpJob: Job? = null
    private var collectorJob: Job? = null

    private val _closedState = MutableStateFlow(false)

    /** True once this queue can never send again, whoever closed it. */
    val closedState: StateFlow<Boolean> = _closedState.asStateFlow()

    private val closed: Boolean get() = _closedState.value

    /** A late answer from the previous command must be drained before reuse. */
    @Volatile
    private var drainRequired = false

    fun start(): Unit = synchronized(lifecycleLock) {
        if (closed || pumpJob != null) return@synchronized
        collectorJob = scope.launch {
            link.incoming().collect { bytes -> parser.accept(bytes) }
        }.also { it.invokeOnCompletion { close() } }
        pumpJob = scope.launch {
            for (command in queue) {
                if (!command.result.isCompleted) execute(command)
            }
        }.also { it.invokeOnCompletion { close() } }
    }

    fun submit(command: AdapterCommand): AdapterCommand = synchronized(lifecycleLock) {
        if (closed) {
            cancelCommand(command)
        } else {
            pending.add(command)
            command.result.invokeOnCompletion { synchronized(lifecycleLock) { pending.remove(command) } }
            if (queue.trySend(command).isFailure) cancelCommand(command)
        }
        command
    }

    suspend fun send(text: String, timeoutMs: Long = AdapterCommand.DEFAULT_TIMEOUT_MS): CommandResult =
        submit(AdapterCommand(text, timeoutMs)).await()

    /**
     * Convenience for the many fire-and-forget setup commands where the
     * answer is informational. Still logged and still awaited so the queue
     * stays ordered.
     */
    suspend fun sendTolerant(text: String, timeoutMs: Long = AdapterCommand.DEFAULT_TIMEOUT_MS): CommandResult =
        send(text, timeoutMs)

    suspend fun cancelAll(): Unit = synchronized(lifecycleLock) {
        if (pending.isNotEmpty()) drainRequired = true
        pending.toList().forEach(::cancelCommand)
        while (queue.tryReceive().isSuccess) {
            // All accepted commands were completed through the pending registry.
        }
    }

    fun close(): Unit = synchronized(lifecycleLock) {
        _closedState.value = true
        queue.close()
        pending.toList().forEach(::cancelCommand)
        while (queue.tryReceive().isSuccess) {
            // Also release channel references; completion does not depend on the pump.
        }
        pumpJob?.cancel()
        collectorJob?.cancel()
        Unit
    }

    private fun finish(command: AdapterCommand, result: CommandResult, started: Long, error: String? = null) {
        if (command.result.complete(result)) {
            rawLog.add(LogEntry(started, command.text, result.lines, result.elapsedMs, error))
        }
    }

    private fun cancelCommand(command: AdapterCommand) {
        finish(command, CommandResult(command.text, emptyList(), 0, timedOut = false, cancelled = true), clock(), "Cancelled")
    }

    private suspend fun execute(command: AdapterCommand) {
        val started = clock()
        try {
            if (drainRequired) {
                // Without a prompt there is no safe boundary on this untagged stream.
                // Fail closed rather than let an arbitrarily late answer satisfy a new command.
                if (!resynchronise()) {
                    close()
                    return
                }
                drainRequired = false
            }
            parser.reset()
            if (command.result.isCompleted) return
            val wire = command.text.trim() + "\r"
            val lines = withTimeoutOrNull(command.timeoutMs) {
                writeMutex.withLock { link.write(wire.toByteArray(Charsets.US_ASCII)) }
                parser.awaitPrompt()
            }
            if (lines == null || command.result.isCompleted) drainRequired = true
            val elapsed = clock() - started
            val result = CommandResult(
                command = command.text,
                lines = lines.orEmpty(),
                elapsedMs = elapsed,
                timedOut = lines == null,
                cancelled = false,
            )
            finish(command, result, started, if (result.timedOut) "Timed out" else null)
        } catch (e: CancellationException) {
            cancelCommand(command)
            throw e
        } catch (e: Exception) {
            val elapsed = clock() - started
            drainRequired = true
            finish(
                command,
                CommandResult(command.text, emptyList(), elapsed, timedOut = false, cancelled = true),
                started,
                e.message ?: e::class.simpleName,
            )
        }
    }

    /**
     * Gets back to a prompt after a command that never finished in time.
     *
     * First the late answer gets a short chance to arrive on its own. If the
     * adapter is still busy, one space interrupts it: an ELM327 stops at any
     * character, prints STOPPED and its prompt, and drops that character. If it
     * had just finished instead, the space is ignored as part of the next
     * command. A carriage return must not be used here, because on its own it
     * repeats the last command.
     *
     * Exactly one prompt answers the outstanding command in either case, so the
     * stream is in step again. False means the adapter is not responding.
     */
    private suspend fun resynchronise(): Boolean {
        if (withTimeoutOrNull(STALE_RESPONSE_DRAIN_MS) { parser.awaitPrompt() } != null) return true
        return try {
            withTimeoutOrNull(INTERRUPT_TIMEOUT_MS) {
                writeMutex.withLock { link.write(INTERRUPT) }
                parser.awaitPrompt()
            } != null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STALE_RESPONSE_DRAIN_MS = 250L

        /** Long enough for a K-line start-up the adapter cannot stop half way. */
        private const val INTERRUPT_TIMEOUT_MS = 3_000L

        private val INTERRUPT = " ".toByteArray(Charsets.US_ASCII)
    }
}

/**
 * Splits the adapter's byte stream into lines terminated by the ELM prompt '>'.
 *
 * ELM clones answer with CRLF-separated lines and a trailing '>'. BLE packets
 * may split or coalesce arbitrarily, so this works on a byte buffer, not on
 * packet boundaries.
 */
class LineAssembler {
    private val buffer = StringBuilder()
    private val lines = mutableListOf<String>()
    private var promptSeen = false
    private var waiter: CompletableDeferred<List<String>>? = null

    @Synchronized
    fun reset() {
        buffer.clear()
        lines.clear()
        promptSeen = false
        waiter = null
    }

    @Synchronized
    fun accept(bytes: ByteArray) {
        for (b in bytes) {
            val c = (b.toInt() and 0xFF).toChar()
            when {
                c == '>' -> {
                    val tail = buffer.toString().trim()
                    if (tail.isNotEmpty()) lines.add(tail)
                    buffer.clear()
                    promptSeen = true
                    val w = waiter
                    waiter = null
                    w?.complete(lines.toList())
                }
                c == '\r' || c == '\n' -> {
                    val line = buffer.toString().trim()
                    if (line.isNotEmpty()) lines.add(line)
                    buffer.clear()
                }
                // The adapter can slip a zero byte into its output. It is never data.
                c == '\u0000' -> Unit
                else -> buffer.append(c)
            }
        }
    }

    suspend fun awaitPrompt(): List<String> {
        val existing = synchronized(this) {
            if (promptSeen) lines.toList() else null
        }
        if (existing != null) return existing
        val deferred = CompletableDeferred<List<String>>()
        synchronized(this) {
            if (promptSeen) return lines.toList()
            waiter = deferred
        }
        return deferred.await()
    }
}
