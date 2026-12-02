package com.odeeby.core.simulator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UdsEcuTest {

    private fun ecu() = UdsEcu()

    @Test
    fun `read VIN DID`() {
        val e = ecu()
        val response = e.handle(byteArrayOf(0x22, 0xF1.toByte(), 0x90.toByte()), "7E1")
        assertEquals(0x62, response!![0].toInt() and 0xFF)
        assertEquals("WVWZZZ1JZXW000001", String(response.copyOfRange(3, response.size), Charsets.US_ASCII))
    }

    @Test
    fun `unknown DID returns requestOutOfRange`() {
        val e = ecu()
        val response = e.handle(byteArrayOf(0x22, 0x12, 0x34), "7E1")
        assertArrayEquals(byteArrayOf(0x7F, 0x22, 0x31), response)
    }

    @Test
    fun `write DID requires security unlock`() {
        val e = ecu()
        val response = e.handle(byteArrayOf(0x2E, 0xF1.toByte(), 0x98.toByte(), 0x01), "7E1")
        assertArrayEquals(byteArrayOf(0x7F, 0x2E, 0x33), response)
        assertTrue(e.writesReceived.isEmpty())
    }

    @Test
    fun `identification DIDs cannot be written even when unlocked`() {
        val e = ecu()
        e.handle(byteArrayOf(0x27, 0x01), "7E1")
        val seedResponse = e.handle(byteArrayOf(0x27, 0x01), "7E1")!!
        val seed = ((seedResponse[2].toInt() and 0xFF) shl 8) or (seedResponse[3].toInt() and 0xFF)
        val key = UdsEcu.testKey(seed)
        e.handle(byteArrayOf(0x27, 0x02, (key ushr 8).toByte(), (key and 0xFF).toByte()), "7E1")
        assertTrue(e.securityUnlocked)
        val response = e.handle(byteArrayOf(0x2E, 0xF1.toByte(), 0x90.toByte(), 0x01), "7E1")
        assertArrayEquals(byteArrayOf(0x7F, 0x2E, 0x31), response)
    }

    @Test
    fun `F198 is writable after unlock`() {
        val e = ecu()
        val seedResponse = e.handle(byteArrayOf(0x27, 0x01), "7E1")!!
        val seed = ((seedResponse[2].toInt() and 0xFF) shl 8) or (seedResponse[3].toInt() and 0xFF)
        val key = UdsEcu.testKey(seed)
        e.handle(byteArrayOf(0x27, 0x02, (key ushr 8).toByte(), (key and 0xFF).toByte()), "7E1")
        val response = e.handle(byteArrayOf(0x2E, 0xF1.toByte(), 0x98.toByte(), 0x01), "7E1")
        assertEquals(0x6E, response!![0].toInt() and 0xFF)
        assertEquals(1, e.writesReceived.size)
    }

    @Test
    fun `bad key returns invalidKey and locks`() {
        val e = ecu()
        e.handle(byteArrayOf(0x27, 0x01), "7E1")
        val response = e.handle(byteArrayOf(0x27, 0x02, 0x00, 0x00), "7E1")
        assertArrayEquals(byteArrayOf(0x7F, 0x27, 0x35), response)
        assertFalse(e.securityUnlocked)
    }

    @Test
    fun `clear DTC is refused in default session`() {
        val e = ecu()
        val response = e.handle(byteArrayOf(0x14, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()), "7E1")
        assertArrayEquals(byteArrayOf(0x7F, 0x14, 0x7F), response)
        assertEquals(2, e.dtcStore.size)
    }

    @Test
    fun `clear DTC works in extended session`() {
        val e = ecu()
        e.handle(byteArrayOf(0x10, 0x03), "7E1")
        val response = e.handle(byteArrayOf(0x14, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()), "7E1")
        assertArrayEquals(byteArrayOf(0x54), response)
        assertEquals(0, e.dtcStore.size)
        assertEquals(1, e.writesReceived.size)
    }

    @Test
    fun `unknown service is silent by default`() {
        val e = ecu()
        assertEquals(null, e.handle(byteArrayOf(0x99.toByte()), "7E1"))
    }

    @Test
    fun `unknown service can return serviceNotSupported`() {
        val e = UdsEcu(silentOnUnknown = false)
        assertArrayEquals(byteArrayOf(0x7F, 0x99.toByte(), 0x11), e.handle(byteArrayOf(0x99.toByte()), "7E1"))
    }

    @Test
    fun `DTC read returns records`() {
        val e = ecu()
        val response = e.handle(byteArrayOf(0x19, 0x02, 0xFF.toByte()), "7E1")!!
        assertEquals(0x59, response[0].toInt() and 0xFF)
        assertEquals(0x02, response[1].toInt() and 0xFF)
        assertEquals(3 + 2 * 4, response.size)
    }

    @Test
    fun `response pending on session change is modelled`() {
        val e = UdsEcu(respondPendingOnSession = true)
        val response = e.handle(byteArrayOf(0x10, 0x03), "7E1")!!
        assertEquals(listOf(0x7F, 0x10, 0x78), response.take(3).map { it.toInt() and 0xFF })
        assertEquals(0x50, response[3].toInt() and 0xFF)
    }
}
