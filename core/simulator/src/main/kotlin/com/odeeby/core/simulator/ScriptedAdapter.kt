package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterLink
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * An adapter that prints exactly the lines a test gives it.
 *
 * [FakeAdapter] models whole ECUs and always answers in good order. This one is
 * for what it cannot do: damaged lines, refusals, adapter messages, and an
 * adapter that is still busy when the app stops waiting.
 *
 * [answer] returns the lines for a command, [HANGS] when no prompt follows, or
 * null for the default: `OK` for adapter settings and `NO DATA` for the car.
 */
class ScriptedAdapter(
    private val answer: (String) -> List<String>? = { null },
) : AdapterLink {

    private val linkStateFlow = MutableStateFlow(LinkState.CONNECTED)
    override val connectionState: Flow<LinkState> = linkStateFlow.asStateFlow()
    override val isConnected: Boolean get() = linkStateFlow.value == LinkState.CONNECTED

    private val incomingFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = Int.MAX_VALUE)

    /** Every command, in order. An interrupting space is recorded as [INTERRUPT]. */
    val written = mutableListOf<String>()

    /** False when even an interrupt no longer brings the prompt back. */
    var interruptible: Boolean = true

    private var busy = false

    override suspend fun write(bytes: ByteArray) {
        if (!isConnected) error("Scripted adapter is not connected")
        val text = bytes.toString(Charsets.US_ASCII)
        if (busy) {
            // A busy ELM327 stops at any character and drops that character.
            written.add(if (text.isBlank()) INTERRUPT else text.trim())
            if (interruptible) {
                busy = false
                print(listOf("STOPPED"))
            }
            return
        }
        val command = text.trim()
        written.add(command)
        val lines = answer(command) ?: defaultAnswer(command)
        if (lines === HANGS) busy = true else print(lines)
    }

    override fun incoming(): Flow<ByteArray> = incomingFlow.asSharedFlow()

    override suspend fun close() {
        linkStateFlow.value = LinkState.DISCONNECTED
    }

    fun dropLink() {
        linkStateFlow.value = LinkState.DISCONNECTED
    }

    private fun print(lines: List<String>) {
        incomingFlow.tryEmit((lines.joinToString("") { it + "\r" } + "\r>").toByteArray(Charsets.US_ASCII))
    }

    private fun defaultAnswer(command: String): List<String> = when {
        command == "ATRV" -> listOf("12.6V")
        command == "ATDPN" -> listOf("A0")
        command.startsWith("AT") -> listOf("OK")
        command.startsWith("ST") || command.startsWith("VT") -> listOf("?")
        else -> listOf("NO DATA")
    }

    companion object {
        /** The adapter stays busy and prints no prompt. */
        val HANGS: List<String> = listOf("(no prompt)")

        const val INTERRUPT = "(space)"
    }
}
