package com.odeeby.app.adapter

import com.odeeby.core.obd.Transport
import org.junit.Assert.assertEquals
import org.junit.Test

class BluetoothCandidatesTest {
    @Test
    fun `BLE results augment bonded classic adapters instead of replacing them`() {
        val classic = AdapterCandidate("vLinker Classic", "AA", Transport.SPP, vgate = true, bonded = true)
        val ble = AdapterCandidate("vLinker BLE", "BB", Transport.BLE, vgate = true, bonded = false)
        val merged = mergeAdapterCandidates(listOf(classic), listOf(ble))

        assertEquals(setOf("AA" to Transport.SPP, "BB" to Transport.BLE), merged.map { it.address to it.transport }.toSet())
    }

    @Test
    fun `duplicate transport and address appears only once`() {
        val first = AdapterCandidate("Classic", "AA", Transport.SPP, vgate = true, bonded = true)
        val duplicate = first.copy(name = "Renamed")
        val merged = mergeAdapterCandidates(listOf(first), listOf(duplicate))
        assertEquals(1, merged.size)
    }
}
