@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.odeeby.core.transportbt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SppTransportTest {
    /** Like BluetoothSocket, blocking operations do not react to cancelling a Job. Only close wakes them. */
    private class Socket : SerialSocket {
        val entered = CountDownLatch(1)
        val writing = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val closes = AtomicInteger()
        var blockConnect = false
        var revoke = false

        override fun connect() {
            entered.countDown()
            if (revoke) throw SecurityException("Lost permission")
            if (blockConnect) waitUntilClosed()
        }

        override fun write(bytes: ByteArray) {
            writing.complete(Unit)
            waitUntilClosed()
        }

        override fun read(buffer: ByteArray): Int {
            waitUntilClosed()
            return -1
        }

        private fun waitUntilClosed() {
            if (!closed.await(5, TimeUnit.SECONDS)) throw IOException("Test socket was never closed")
        }

        override fun close() {
            closes.incrementAndGet()
            closed.countDown()
        }
    }

    @Test
    fun `connect deadline closes the blocked socket even with no session owner yet`() = runTest {
        val socket = Socket().apply { blockConnect = true }
        val link = SppTransport({ socket }, backgroundScope, Dispatchers.IO)
        val opening = async { link.connect() }
        runCurrent()
        assertTrue(socket.entered.await(2, TimeUnit.SECONDS))
        advanceTimeBy(15_000)
        runCurrent()
        assertFalse(opening.await())
        assertFalse(link.isConnected)
        assertEquals(1, socket.closes.get())
    }

    @Test
    fun `caller cancellation unblocks a pending connect or flush without acquiring the write lock`() = runBlocking {
        withTimeout(3_000) {
            for (connect in listOf(true, false)) {
                val socket = Socket().apply { blockConnect = connect }
                val link = SppTransport({ socket }, this)
                val operation = launch(Dispatchers.Default) {
                    if (link.connect()) link.write(byteArrayOf(1))
                }
                assertTrue(socket.entered.await(2, TimeUnit.SECONDS))
                if (!connect) socket.writing.await()
                operation.cancelAndJoin()
                assertTrue(operation.isCancelled)
                link.close()
                assertEquals(1, socket.closes.get())
                assertFalse(link.isConnected)
            }
        }
    }

    @Test
    fun `permission revocation on open cannot leak a socket or publish success`() = runBlocking {
        val socket = Socket().apply { revoke = true }
        val link = SppTransport({ socket }, this)
        assertFalse(link.connect())
        assertEquals(1, socket.closes.get())
        assertFalse(link.isConnected)
    }
}
