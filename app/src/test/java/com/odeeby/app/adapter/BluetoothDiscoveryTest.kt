@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.odeeby.app.adapter

import com.odeeby.core.obd.Transport
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothDiscoveryTest {
    private class Radio : DiscoveryRadio {
        var availability = RadioStatus.READY
        var bondedReads = 0
        val scans = mutableListOf<ScanEvents>()
        var stops = 0
        var revokeOnStart = false
        var revokeOnStop = false
        var revokeOnList = false
        var failImmediately = false

        override fun status() = availability

        override fun bonded(): List<DiscoveredDevice> {
            bondedReads++
            if (revokeOnList) throw SecurityException("No longer allowed")
            return listOf(DiscoveredDevice("Headphones", "11"), DiscoveredDevice("vLinker MC-Android", "22"))
        }

        override fun scan(events: ScanEvents): ActiveScan {
            if (revokeOnStart) throw SecurityException("Access denied")
            scans += events
            if (failImmediately) events.failed("Could not start")
            return ActiveScan {
                stops++
                if (revokeOnStop) throw SecurityException("Access denied")
            }
        }
    }

    @Test
    fun `permission radio and hardware failures never list stale adapters and recover on refresh`() = runTest {
        val radio = Radio()
        val discovery = BluetoothDiscovery(radio, backgroundScope)
        for (error in listOf(RadioStatus.NO_PERMISSION, RadioStatus.ABSENT, RadioStatus.OFF, RadioStatus.UNAVAILABLE)) {
            val reads = radio.bondedReads
            radio.availability = error
            discovery.startBleScan()
            assertEquals(error.reason, discovery.state.value.problem)
            assertTrue(discovery.state.value.candidates.isEmpty())
            assertFalse(discovery.state.value.ready)
            assertEquals(reads, radio.bondedReads)
            assertTrue(radio.scans.isEmpty())
            radio.availability = RadioStatus.READY
            assertTrue(discovery.refresh())
            assertNull(discovery.state.value.problem)
            assertEquals(Transport.SPP, discovery.state.value.candidates.single().transport)
        }
    }

    @Test
    fun `Classic and BLE addresses never overwrite each other and a scan ends at twelve seconds`() = runTest {
        val radio = Radio()
        val discovery = BluetoothDiscovery(radio, backgroundScope)
        discovery.startBleScan()
        discovery.startBleScan()
        val events = radio.scans.single()
        events.found(DiscoveredDevice("Fitness band", "33"))
        repeat(3) { events.found(DiscoveredDevice("vLinker MC-IOS", "22")) }
        discovery.refresh()
        assertEquals(listOf(Transport.SPP, Transport.BLE), discovery.state.value.candidates.map { it.transport })
        advanceTimeBy(11_999)
        assertTrue(discovery.state.value.scanning)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(discovery.state.value.scanning)
        assertNull(discovery.state.value.problem)
        assertEquals(1, radio.stops)
        events.found(DiscoveredDevice("vLinker MC+", "44"))
        assertEquals(2, discovery.state.value.candidates.size)
        discovery.leave()
        assertEquals(Transport.SPP, discovery.state.value.candidates.single().transport)
    }

    @Test
    fun `a stopped scan cannot add results report errors or stop its replacement`() = runTest {
        val radio = Radio()
        val discovery = BluetoothDiscovery(radio, backgroundScope)
        discovery.startBleScan()
        val old = radio.scans.single()
        advanceTimeBy(6_000)
        discovery.stopBleScan()
        discovery.startBleScan()
        old.permissionLost()
        old.found(DiscoveredDevice("vLinker MC+", "44"))
        old.failed("Old failure")
        advanceTimeBy(7_000)
        assertEquals(1, discovery.state.value.candidates.size)
        assertTrue(discovery.state.value.scanning)
        assertNull(discovery.state.value.problem)
        radio.scans.last().failed("BLE scan failed (code 2)")
        assertEquals("BLE scan failed (code 2)", discovery.state.value.problem)
        assertEquals(2, radio.stops)
        assertFalse(discovery.state.value.scanning)
        discovery.stopBleScan()
        assertEquals(2, radio.stops)
    }

    @Test
    fun `a synchronous failure during startup still releases the scanner`() = runTest {
        val radio = Radio().apply { failImmediately = true }
        val discovery = BluetoothDiscovery(radio, backgroundScope)
        discovery.startBleScan()
        assertEquals("Could not start", discovery.state.value.problem)
        assertFalse(discovery.state.value.scanning)
        assertEquals(1, radio.stops)
    }

    @Test
    fun `revoke on bonded read start callback and stop always clears candidates and permits retry`() = runTest {
        val radio = Radio()
        val discovery = BluetoothDiscovery(radio, backgroundScope)
        fun checkRevoked() {
            assertTrue(discovery.state.value.candidates.isEmpty())
            assertFalse(discovery.state.value.scanning)
            assertFalse(discovery.state.value.ready)
            assertEquals(RadioStatus.NO_PERMISSION.reason, discovery.state.value.problem)
        }
        radio.revokeOnList = true
        discovery.refresh()
        checkRevoked()
        radio.revokeOnList = false
        radio.revokeOnStart = true
        discovery.startBleScan()
        checkRevoked()
        radio.revokeOnStart = false
        discovery.startBleScan()
        radio.scans.last().permissionLost()
        checkRevoked()
        discovery.startBleScan()
        radio.revokeOnStop = true
        discovery.stopBleScan()
        checkRevoked()
        assertTrue(discovery.refresh())
        assertEquals(2, radio.stops)
    }
}
