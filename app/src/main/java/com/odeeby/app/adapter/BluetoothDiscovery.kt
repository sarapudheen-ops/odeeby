package com.odeeby.app.adapter

import com.odeeby.core.obd.Transport
import com.odeeby.core.transportbt.VgateNames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A Bluetooth device the user can try to connect to. */
data class AdapterCandidate(
    val name: String,
    val address: String,
    val transport: Transport,
    val vgate: Boolean,
    val bonded: Boolean,
)

internal enum class RadioStatus(val reason: String?) {
    READY(null),
    NO_PERMISSION("Bluetooth permission is needed to list adapters."),
    ABSENT("This phone reports no Bluetooth adapter."),
    OFF("Bluetooth is switched off. Turn it on to find the adapter."),
    UNAVAILABLE("Bluetooth is unavailable. Check settings and refresh the list."),
}

internal data class DiscoveredDevice(val name: String, val address: String)

internal fun interface ActiveScan {
    fun stop()
}

internal interface ScanEvents {
    fun found(device: DiscoveredDevice)
    fun failed(reason: String)
    fun permissionLost()
}

internal interface DiscoveryRadio {
    fun status(): RadioStatus
    fun bonded(): List<DiscoveredDevice>
    fun scan(events: ScanEvents): ActiveScan
}

internal data class DiscoveryState(
    val candidates: List<AdapterCandidate> = emptyList(),
    val scanning: Boolean = false,
    val problem: String? = null,
    val ready: Boolean = false,
)

/**
 * UI-thread discovery, including Android scan callbacks. Bonded and nearby
 * devices have independent lifetimes. A stopped callback can never change a
 * replacement scan, even if the platform calls back during start or stop.
 */
internal class BluetoothDiscovery(private val radio: DiscoveryRadio, private val scope: CoroutineScope) {
    private val current = MutableStateFlow(DiscoveryState())
    val state = current.asStateFlow()
    private var bonded = emptyList<AdapterCandidate>()
    private val nearby = linkedMapOf<String, AdapterCandidate>()
    private var active: Scan? = null

    private inner class Scan : ScanEvents {
        var handle: ActiveScan? = null
        var timer: Job? = null

        override fun found(device: DiscoveredDevice) {
            if (active !== this || !VgateNames.isVgateBle(device.name)) return
            nearby[device.address] = AdapterCandidate(device.name, device.address, Transport.BLE, vgate = true, bonded = false)
            publish()
        }

        override fun failed(reason: String) {
            if (active === this) stopBleScan(reason)
        }

        override fun permissionLost() {
            if (active === this) unavailable(RadioStatus.NO_PERMISSION)
        }
    }

    /** Always retry, even if permission, radio presence or enabled state failed last time. */
    fun refresh(): Boolean {
        val status = try {
            val availability = radio.status()
            if (availability == RadioStatus.READY) {
                bonded = radio.bonded().filter { VgateNames.isVgateClassic(it.name) }.distinctBy { it.address }.map {
                    AdapterCandidate(it.name, it.address, Transport.SPP, vgate = true, bonded = true)
                }.sortedBy { it.name }
            }
            availability
        } catch (_: SecurityException) {
            RadioStatus.NO_PERMISSION
        } catch (_: RuntimeException) {
            RadioStatus.UNAVAILABLE
        }
        if (status == RadioStatus.READY) publish() else unavailable(status)
        return status == RadioStatus.READY
    }

    private fun unavailable(status: RadioStatus) {
        releaseScan()
        bonded = emptyList()
        nearby.clear()
        current.value = DiscoveryState(problem = status.reason)
    }

    private fun publish(problem: String? = null) {
        val candidates = bonded + nearby.values.sortedBy { it.name }
        current.value = DiscoveryState(candidates, scanning = active != null, problem = problem, ready = true)
    }

    fun startBleScan() {
        if (active != null || !refresh()) return
        nearby.clear()
        val attempt = Scan()
        active = attempt
        publish()
        try {
            val handle = radio.scan(attempt)
            if (active !== attempt) {
                // A platform failure may already have ended this attempt.
                handle.stop()
                return
            }
            attempt.handle = handle
            attempt.timer = scope.launch {
                delay(SCAN_MS)
                if (active === attempt) {
                    val note = if (nearby.isEmpty()) "No vLinker BLE adapter found. Check adapter power and scan again." else null
                    stopBleScan(note)
                }
            }
        } catch (_: SecurityException) {
            unavailable(RadioStatus.NO_PERMISSION)
        } catch (_: RuntimeException) {
            attempt.failed("Could not start BLE scanning. Check Bluetooth settings and try again.")
        }
    }

    fun stopBleScan(problem: String? = null) {
        if (active == null) return
        val error = releaseScan()
        when (error) {
            is SecurityException -> unavailable(RadioStatus.NO_PERMISSION)
            null -> publish(problem)
            else -> publish(problem ?: "Could not stop BLE scanning. Check Bluetooth settings.")
        }
    }

    /** A BLE address can rotate. Leaving this list requires a fresh scan. */
    fun leave() {
        stopBleScan()
        nearby.clear()
        if (current.value.ready) publish(current.value.problem)
    }

    private fun releaseScan(): RuntimeException? {
        val attempt = active ?: return null
        active = null
        attempt.timer?.cancel()
        return try {
            attempt.handle?.stop()
            null
        } catch (e: RuntimeException) {
            e
        }
    }

    private companion object {
        const val SCAN_MS = 12_000L
    }
}
