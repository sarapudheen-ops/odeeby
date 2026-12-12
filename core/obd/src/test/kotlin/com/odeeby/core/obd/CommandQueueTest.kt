package com.odeeby.core.obd

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The queue must never leave a caller waiting after shutdown. This is what
 * makes [AdapterManager] able to close a dead link without hanging the UI.
 */
class CommandQueueTest {

    private class SilentLink : AdapterLink {
        override val isConnected: Boolean = true
        override val connectionState: Flow<LinkState> = MutableStateFlow(LinkState.CONNECTED)
        override suspend fun write(bytes: ByteArray) = Unit
        override fun incoming(): Flow<ByteArray> = emptyFlow()
        override suspend fun close() = Unit
    }

    @Test
    fun `close completes queued and in-flight commands`() = runTest {
        val queue = CommandQueue(SilentLink(), backgroundScope)
        queue.start()
        val commands = List(3) { queue.submit(AdapterCommand("0100", timeoutMs = 10_000)) }

        runCurrent()
        queue.close()
        runCurrent()

        assertTrue(commands.all { it.await().cancelled })
    }

    @Test
    fun `submit after close completes immediately`() = runTest {
        val queue = CommandQueue(SilentLink(), backgroundScope)
        queue.start()
        queue.close()

        val command = queue.submit(AdapterCommand("0100"))
        assertTrue(command.await().cancelled)
    }

    @Test
    fun `acknowledged requires a positive adapter acknowledgement`() {
        fun result(vararg lines: String) = CommandResult(
            command = "TEST",
            lines = lines.toList(),
            elapsedMs = 0,
            timedOut = false,
            cancelled = false,
        )

        assertTrue(result("OK").acknowledged)
        assertTrue(result("ok").acknowledged)
        assertFalse(result("").acknowledged)
        assertFalse(result("ERROR").acknowledged)
        assertFalse(result("?").acknowledged)
        assertFalse(result("NO DATA").acknowledged)
        assertFalse(result("OK").copy(timedOut = true).acknowledged)
        assertFalse(result("OK").copy(cancelled = true).acknowledged)

        assertTrue(result("7E8 04 41 0C 1A F8").hasResponse)
        assertFalse(result("OK").hasResponse)
        assertFalse(result("?").hasResponse)
        assertFalse(result("CAN ERROR").hasResponse)
        assertFalse(result("UNABLE TO CONNECT").hasResponse)
    }
}
