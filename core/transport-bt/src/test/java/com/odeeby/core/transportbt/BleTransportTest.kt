@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.odeeby.core.transportbt

import android.bluetooth.BluetoothGattCharacteristic
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BleTransportTest {
    /** A busy platform rejects attempts to queue the next operation before its callback. */
    private class Port : GattPort {
        lateinit var events: GattEvents
        val steps = mutableListOf<GattStep>()
        val writes = mutableListOf<ByteArray>()
        var closes = 0
        var pending: GattStep? = null
        var reject: GattStep? = null
        var fail: GattStep? = null
        var hold: GattStep? = null
        var revoke: GattStep? = null

        override fun connect(events: GattEvents): Boolean {
            this.events = events
            return queue(GattStep.CONNECT)
        }

        override fun discover() = queue(GattStep.SERVICES)

        override fun subscribe() = queue(GattStep.SUBSCRIBE)

        override fun write(bytes: ByteArray): Boolean {
            writes.add(bytes)
            return queue(GattStep.WRITE)
        }

        override fun close() {
            closes++
        }

        private fun queue(step: GattStep): Boolean {
            check(closes == 0 && pending == null) { "Bluetooth busy or closed" }
            steps.add(step)
            if (step == revoke) throw SecurityException("Permission withdrawn")
            if (step == reject) return false
            pending = step
            if (step != hold) complete()
            return true
        }

        fun complete() {
            val op = checkNotNull(pending)
            pending = null
            events.complete(op, op != fail)
        }
    }

    @Test
    fun `CCCD success is required and other callbacks cannot complete setup`() = runTest {
        val port = Port().apply { hold = GattStep.SUBSCRIBE }
        val ble = BleTransport(port)
        val opening = async { ble.connect() }
        runCurrent()
        assertEquals(listOf(GattStep.CONNECT, GattStep.SERVICES, GattStep.SUBSCRIBE), port.steps)
        port.events.complete(GattStep.WRITE, true)
        port.events.complete(GattStep.SERVICES, true)
        runCurrent()
        assertFalse(ble.isConnected)
        assertFalse(opening.isCompleted)
        port.complete()
        assertTrue(opening.await())
        assertTrue(ble.isConnected)
        ble.close()
        assertEquals(1, port.closes)
    }

    @Test
    fun `all setup rejections errors timeouts and permission revocations close immediately`() = runTest {
        for (step in listOf(GattStep.CONNECT, GattStep.SERVICES, GattStep.SUBSCRIBE)) {
            val ports = listOf(Port().apply { reject = step }, Port().apply { fail = step }, Port().apply { revoke = step })
            for (port in ports + Port().apply { hold = step }) {
                val ble = BleTransport(port)
                val start = testScheduler.currentTime
                assertFalse(ble.connect())
                val budget = if (port.hold != null) step.timeoutMs else 0L
                assertEquals(budget, testScheduler.currentTime - start)
                assertNotNull(ble.failureReason)
                port.events.complete(step, true)
                assertFalse(ble.isConnected)
                assertFalse(ble.connect())
                ble.close()
                assertEquals(1, port.closes)
            }
        }
    }

    @Test
    fun `cancelling during subscription or losing the peripheral settles the waiter and retires its handle`() = runTest {
        for (cancel in listOf(true, false)) {
            val port = Port().apply { hold = GattStep.SUBSCRIBE }
            val ble = BleTransport(port)
            val opening = async { ble.connect() }
            runCurrent()
            if (cancel) {
                opening.cancelAndJoin()
                assertTrue(opening.isCancelled)
            } else {
                port.events.disconnected()
                assertFalse(opening.await())
            }
            port.complete()
            port.events.received(byteArrayOf(1))
            assertEquals(0L, testScheduler.currentTime)
            assertFalse(ble.isConnected)
            assertEquals(1, port.closes)
        }
    }

    @Test
    fun `write waits for every chunk including the last before admitting another command`() = runTest {
        val port = Port().apply { hold = GattStep.WRITE }
        val ble = BleTransport(port)
        assertTrue(ble.connect())
        val payload = ByteArray(45) { it.toByte() }
        val first = launch { ble.write(payload) }
        val second = launch { ble.write(byteArrayOf(99)) }
        for (count in 1..4) {
            runCurrent()
            assertEquals(count, port.writes.size)
            assertEquals(count == 4, first.isCompleted)
            assertFalse(second.isCompleted)
            port.complete()
        }
        second.join()
        assertEquals(listOf(20, 20, 5, 1), port.writes.map { it.size })
        assertArrayEquals(payload + 99.toByte(), port.writes.reduce { a, b -> a + b })
        ble.close()
    }

    @Test
    fun `no write failure can be reported as successful or followed by a second chunk`() = runTest {
        for (port in listOf(
            Port().apply { reject = GattStep.WRITE },
            Port().apply { fail = GattStep.WRITE },
            Port().apply {
                hold = GattStep.WRITE
            },
        )) {
            val ble = BleTransport(port)
            assertTrue(ble.connect())
            val failure = runCatching { ble.write(ByteArray(45)) }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals(1, port.writes.size)
            assertFalse(ble.isConnected)
            assertEquals(1, port.closes)
        }
    }

    @Test
    fun `notifications are copied and overflow fails the link rather than silently dropping bytes`() = runTest {
        val port = Port()
        val ble = BleTransport(port)
        assertTrue(ble.connect())
        val bytes = byteArrayOf(1, 2, 3)
        port.events.received(bytes)
        bytes[0] = 9
        assertArrayEquals(byteArrayOf(1, 2, 3), ble.incoming().first())
        repeat(257) { port.events.received(bytes) }
        assertEquals(LinkState.FAILED, ble.connectionState.value)
        assertEquals(1, port.closes)
    }

    @Test
    fun `only known endpoints and supported write types are eligible`() {
        assertNull(VgateGatt.layout("unrelated"))
        val vgate = requireNotNull(VgateGatt.layout(VgateGatt.VGATE_SERVICE))
        assertEquals(VgateGatt.VGATE_CHARACTERISTIC, vgate.notifications)
        assertEquals(vgate.notifications, vgate.writes)
        val feasy = requireNotNull(VgateGatt.layout(VgateGatt.FEASYCOM_SERVICE))
        assertEquals(VgateGatt.FEASYCOM_NOTIFY, feasy.notifications)
        assertEquals(VgateGatt.FEASYCOM_WRITE, feasy.writes)
        val write = BluetoothGattCharacteristic.PROPERTY_WRITE
        val noResponse = BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
        assertEquals(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE, VgateGatt.writeType(noResponse))
        assertEquals(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT, VgateGatt.writeType(write or noResponse))
        assertNull(VgateGatt.writeType(BluetoothGattCharacteristic.PROPERTY_NOTIFY))
    }
}
