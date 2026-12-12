package com.odeeby.core.obd

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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

    private class ScriptedLink(private val scope: CoroutineScope) : AdapterLink {
        override val isConnected: Boolean = true
        override val connectionState: Flow<LinkState> = MutableStateFlow(LinkState.CONNECTED)
        private val responses = MutableSharedFlow<ByteArray>(extraBufferCapacity = 16)
        var slowWriteCompleted = false

        override suspend fun write(bytes: ByteArray) {
            when (bytes.toString(Charsets.US_ASCII).trim()) {
                "OLD" -> scope.launch {
                    delay(50)
                    responses.emit("OLD>".toByteArray())
                }
                "NEW" -> scope.launch {
                    delay(50)
                    responses.emit("NEW>".toByteArray())
                }
                "SLOW" -> {
                    delay(100)
                    slowWriteCompleted = true
                }
            }
        }

        override fun incoming(): Flow<ByteArray> = responses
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
    fun `a late response is drained instead of answering the next command`() = runTest {
        val link = ScriptedLink(backgroundScope)
        val queue = CommandQueue(link, backgroundScope)
        queue.start()

        assertTrue(queue.send("OLD", timeoutMs = 10).timedOut)
        val result = queue.send("NEW", timeoutMs = 1_000)

        assertEquals(listOf("NEW"), result.lines)
        queue.close()
    }

    @Test
    fun `timeout also covers a slow transport write`() = runTest {
        val link = ScriptedLink(backgroundScope)
        val queue = CommandQueue(link, backgroundScope)
        queue.start()

        val result = queue.send("SLOW", timeoutMs = 10)

        assertTrue(result.timedOut)
        assertFalse(link.slowWriteCompleted)
        queue.close()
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
    }
}
