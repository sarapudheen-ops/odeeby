package com.odeeby.core.obd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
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
        get() = lines.any { it.isNotBlank() && !it.equals("NO DATA", true) }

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
    private val inFlight = MutableStateFlow<AdapterCommand?>(null)
    private var pumpJob: Job? = null
    private var collectorJob: Job? = null

    @Volatile
    private var closed = false

    /** A late answer from the previous command must be drained before reuse. */
    @Volatile
    private var drainRequired = false

    fun start() {
        if (pumpJob != null) return
        collectorJob = scope.launch {
            link.incoming().collect { bytes -> parser.accept(bytes) }
        }
        pumpJob = scope.launch {
            for (command in queue) {
                if (closed) {
                    command.result.complete(
                        CommandResult(command.text, emptyList(), 0, timedOut = false, cancelled = true),
                    )
                    continue
                }
                val result = execute(command)
                command.result.complete(result)
            }
        }
    }

    fun submit(command: AdapterCommand): AdapterCommand {
        if (closed || queue.trySend(command).isFailure) cancelCommand(command)
        return command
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

    suspend fun cancelAll() {
        if (inFlight.value != null) drainRequired = true
        inFlight.value?.let(::cancelCommand)
        while (true) {
            val cmd = queue.tryReceive().getOrNull() ?: break
            cancelCommand(cmd)
        }
    }

    fun close() {
        closed = true
        inFlight.value?.let(::cancelCommand)
        while (true) {
            val cmd = queue.tryReceive().getOrNull() ?: break
            cancelCommand(cmd)
        }
        queue.close()
        pumpJob?.cancel()
        collectorJob?.cancel()
        pumpJob = null
        collectorJob = null
    }

    private fun cancelCommand(command: AdapterCommand) {
        command.result.complete(
            CommandResult(command.text, emptyList(), 0, timedOut = false, cancelled = true),
        )
    }

    private suspend fun execute(command: AdapterCommand): CommandResult {
        val started = clock()
        if (drainRequired) {
            withTimeoutOrNull(STALE_RESPONSE_DRAIN_MS) { parser.awaitPrompt() }
            drainRequired = false
        }
        parser.reset()
        val wire = command.text.trim() + "\r"
        inFlight.value = command
        try {
            val lines = withTimeoutOrNull(command.timeoutMs) {
                writeMutex.withLock { link.write(wire.toByteArray(Charsets.US_ASCII)) }
                parser.awaitPrompt()
            }
            if (lines == null) drainRequired = true
            val elapsed = clock() - started
            val result = CommandResult(
                command = command.text,
                lines = lines.orEmpty(),
                elapsedMs = elapsed,
                timedOut = lines == null,
                cancelled = false,
            )
            rawLog.add(LogEntry(started, command.text, result.lines, elapsed, null))
            return result
        } catch (e: CancellationException) {
            rawLog.add(LogEntry(started, command.text, emptyList(), clock() - started, e.message))
            throw e
        } catch (e: Exception) {
            val elapsed = clock() - started
            rawLog.add(LogEntry(started, command.text, emptyList(), elapsed, e.message ?: e::class.simpleName))
            return CommandResult(command.text, emptyList(), elapsed, timedOut = false, cancelled = true)
        } finally {
            if (inFlight.value === command) inFlight.value = null
        }
    }

    companion object {
        private const val STALE_RESPONSE_DRAIN_MS = 250L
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
