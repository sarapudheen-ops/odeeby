package com.odeeby.core.obd

import kotlinx.coroutines.flow.Flow

/**
 * A byte-level link to the adapter. Implemented by the SPP and BLE transports
 * in :core:transport-bt, and by [com.odeeby.core.simulator.FakeAdapter] in
 * tests. Keeping this interface tiny is what lets the whole protocol stack be
 * tested without Bluetooth.
 */
interface AdapterLink {
    /** True while the underlying socket/GATT connection is usable. */
    val isConnected: Boolean

    /** Emits connection state changes. */
    val connectionState: Flow<LinkState>

    /** Writes bytes to the adapter. Must be safe to call from any thread. */
    suspend fun write(bytes: ByteArray)

    /** Stream of bytes received from the adapter. */
    fun incoming(): Flow<ByteArray>

    suspend fun close()
}

enum class LinkState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    FAILED,
}

/** True when no adapter is connected and none is being connected. */
val LinkState.isDown: Boolean get() = this == LinkState.DISCONNECTED || this == LinkState.FAILED

/** Describes a physical adapter so the app can remember per-adapter settings. */
data class AdapterIdentity(
    val transport: Transport,
    val name: String,
    val address: String?,
    val firmwareVersion: String? = null,
    val deviceId: String? = null,
    val deviceDescription: String? = null,
)

enum class Transport {
    SPP,
    BLE,
}

/**
 * One request/response pair captured for the raw log. [request] is exactly
 * what was sent, [responseLines] exactly what came back, including status
 * lines such as "SEARCHING..." or "NO DATA".
 */
data class LogEntry(
    val timestampMs: Long,
    val request: String,
    val responseLines: List<String>,
    val elapsedMs: Long,
    val error: String? = null,
)

/** The raw request/response log. Attachable to a vehicle record. */
class RawLog(private val capacity: Int = 5000) {
    private val entries = ArrayDeque<LogEntry>(capacity)

    @Synchronized
    fun add(entry: LogEntry) {
        if (entries.size >= capacity) entries.removeFirst()
        entries.addLast(entry)
    }

    @Synchronized
    fun snapshot(): List<LogEntry> = entries.toList()

    @Synchronized
    fun clear() = entries.clear()

    fun exportText(): String = buildString {
        appendLine("Odeeby raw adapter log — ${entries.size} entries")
        for (e in snapshot()) {
            appendLine("[${e.timestampMs}] > ${e.request}  (${e.elapsedMs} ms)")
            for (line in e.responseLines) appendLine("    $line")
            if (e.error != null) appendLine("    ! ${e.error}")
        }
    }
}
