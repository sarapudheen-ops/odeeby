@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.odeeby.core.obd

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExchangeTest {
    private class Link(val writeDelay: Long = 0) : AdapterLink {
        override val connectionState = MutableStateFlow(LinkState.CONNECTED)
        override val isConnected get() = connectionState.value == LinkState.CONNECTED
        private val input = Channel<ByteArray>(Channel.UNLIMITED)
        val writes = mutableListOf<String>()
        var closes = 0

        override fun incoming() = input.receiveAsFlow()

        override suspend fun write(bytes: ByteArray) {
            writes += bytes.decodeToString().trim()
            delay(writeDelay)
        }

        suspend fun emit(text: String) = input.send(text.encodeToByteArray())

        override suspend fun close() {
            closes++
            connectionState.value = LinkState.DISCONNECTED
        }
    }

    @Test
    fun `close before first pump tick settles the whole bounded backlog`() = runTest {
        val link = Link()
        val queue = CommandQueue(link, backgroundScope)
        queue.start()
        val commands = List(100) { queue.submit(AdapterCommand("0100")) }
        assertEquals("Command queue full", commands.last().await().error)
        queue.close()
        withTimeout(50) { commands.forEach { assertTrue(it.await().cancelled) } }
        assertTrue(link.writes.isEmpty())
        assertEquals(1, link.closes)
    }

    @Test
    fun `caller cancellation skips queued requests but drains a dispatched response`() = runTest {
        val link = Link()
        val queue = CommandQueue(link, backgroundScope)
        queue.start()
        val first = async { queue.send("0105") }
        val second = async { queue.send("010D") }
        val third = async { queue.send("0105") }
        runCurrent()
        second.cancelAndJoin()
        first.cancelAndJoin()
        link.emit("7E8 03 41 05 82\r")
        runCurrent()
        assertEquals(listOf("0105"), link.writes)
        link.emit(">")
        runCurrent()
        assertEquals(listOf("0105", "0105"), link.writes)
        link.emit("7E8 03 41 05 33\r>")
        assertEquals("7E8 03 41 05 33", third.await().firstLine)
        queue.close()
    }

    @Test
    fun `deadline covers a suspended write and retires the link`() = runTest {
        val link = Link(writeDelay = 200)
        val queue = CommandQueue(link, backgroundScope)
        queue.start()
        assertTrue(queue.send("010C", 10).timedOut)
        assertEquals(10L, testScheduler.currentTime)
        assertTrue(queue.send("010D").cancelled)
        assertEquals(listOf("010C"), link.writes)
        assertEquals(1, link.closes)
    }

    @Test
    fun `late prompt never answers a repeated command`() = runTest {
        val link = Link()
        val queue = CommandQueue(link, backgroundScope)
        queue.start()
        val first = queue.submit(AdapterCommand("010C"))
        val repeated = queue.submit(AdapterCommand("010C", 3000))
        assertTrue(first.await().timedOut)
        delay(100)
        link.emit("7E8 04 41 0C 1F 40\r>")
        assertTrue(repeated.await().cancelled)
        assertEquals(listOf("010C"), link.writes)
    }

    @Test
    fun `queue wait consumes budget and expiry before dispatch does not poison a live link`() = runTest {
        val link = Link()
        val queue = CommandQueue(link, backgroundScope)
        queue.start()
        val first = queue.submit(AdapterCommand("010C"))
        assertTrue(queue.send("010D", 50).timedOut)
        link.emit("7E8 04 41 0C 1F 40\r>")
        assertTrue(first.await().completed)
        assertTrue(link.isConnected)
        assertEquals(listOf("010C"), link.writes)
        queue.close()
    }

    @Test
    fun `two coalesced prompts deliver only the first and oversized replies fail closed`() = runTest {
        val parser = LineAssembler()
        parser.accept("first\r\n>second\r>".encodeToByteArray())
        assertEquals(listOf("first"), parser.awaitPrompt())
        val link = Link()
        val queue = CommandQueue(link, backgroundScope)
        queue.start()
        val result = queue.submit(AdapterCommand("010C"))
        runCurrent()
        link.emit("X".repeat(65_537))
        assertTrue(result.await().error.orEmpty().contains("exceeded"))
        assertFalse(link.isConnected)
    }

    @Test
    fun `cancelling the owning scope completes all waiters`() = runTest {
        val owner = Job()
        val link = Link()
        val queue = CommandQueue(link, CoroutineScope(coroutineContext + owner))
        queue.start()
        val commands = List(3) { queue.submit(AdapterCommand("010C")) }
        runCurrent()
        owner.cancelAndJoin()
        withTimeout(50) { commands.forEach { assertTrue(it.await().cancelled) } }
        assertEquals(1, link.closes)
    }

    @Test
    fun `echo progress and error lines are not data or positive acknowledgements`() {
        listOf("?", "0100", "SEARCHING...", "ERROR", "CAN ERROR", "NO DATA").forEach {
            val response = CommandResult("0100", listOf(it), 0, timedOut = false, cancelled = false)
            assertFalse(it, response.hasResponse)
            assertFalse(it, response.acknowledged)
        }
        assertFalse(CommandResult("ATH1", listOf("OK", "ERROR"), 0, timedOut = false, cancelled = false).acknowledged)
    }
}
