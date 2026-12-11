package com.odeeby.app.adapter

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.odeeby.core.obd.AdapterIdentity
import com.odeeby.core.obd.Transport
import com.odeeby.core.transportbt.VgateNames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A Bluetooth device the user can try to connect to. */
data class AdapterCandidate(
    val name: String,
    val address: String,
    val transport: Transport,
    val vgate: Boolean,
    val bonded: Boolean,
)

/**
 * Bluetooth discovery for the vLinker MC+.
 *
 * SPP: the adapter must be paired in system settings first, so bonded devices
 * are listed directly. BLE: the adapter is never paired, and its address can
 * change on every power cycle, so a scan is required and devices are matched
 * by name, never by MAC address.
 *
 * Nothing here talks to the adapter; it only lists and scans.
 */
class BluetoothDiscovery(private val context: Context) {

    private val _candidates = MutableStateFlow<List<AdapterCandidate>>(emptyList())
    val candidates: StateFlow<List<AdapterCandidate>> = _candidates.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null

    private val bluetoothManager: BluetoothManager?
        get() = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val adapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    val permissions: Array<String>
        get() = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(android.Manifest.permission.BLUETOOTH_SCAN)
                add(android.Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(android.Manifest.permission.ACCESS_FINE_LOCATION)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            }
        }.toTypedArray()

    fun hasPermissions(): Boolean = permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * True when Bluetooth exists, is switched on, and we are allowed to ask.
     *
     * Reading [BluetoothAdapter.isEnabled] needs BLUETOOTH_CONNECT on Android
     * 12+, and throws SecurityException when it is not granted yet. This runs
     * during ViewModel construction — that is, before the permission dialog has
     * even been shown — so an unguarded read there takes the whole process down
     * before the first frame is drawn, and the user gets a blank window. The
     * permission is therefore checked first, and the read is wrapped: "not
     * ready" is the honest answer while we still have no permission.
     */
    fun bluetoothReady(): Boolean {
        if (adapter == null) return false
        if (!hasPermissions()) return false
        return runCatching { adapter?.isEnabled == true }.getOrDefault(false)
    }

    /**
     * Why the adapter list is empty, or null when nothing is wrong.
     *
     * The permission test must come before the [BluetoothAdapter.isEnabled]
     * read for the same reason as [bluetoothReady]: this is what runs while the
     * startup permission dialog is on screen, and reading isEnabled without the
     * grant throws. Reporting "permission needed" is also the more useful
     * message in that state.
     */
    fun bluetoothUnavailableReason(): String? = when {
        adapter == null -> "This phone reports no Bluetooth adapter."
        !hasPermissions() -> "Bluetooth permission is needed to list adapters."
        runCatching { adapter?.isEnabled != true }.getOrDefault(true) ->
            "Bluetooth is switched off. Turn it on to find the adapter."
        else -> null
    }

    /** Lists already-paired SPP adapters and, if allowed, every bonded device. */
    @SuppressLint("MissingPermission")
    fun refreshBonded() {
        val bt = adapter
        if (bt == null || !hasPermissions()) {
            _problem.value = bluetoothUnavailableReason()
            return
        }
        val bonded = runCatching { bt.bondedDevices ?: emptySet() }.getOrDefault(emptySet())
        val known = bonded
            .filter { it.name != null }
            .map {
                AdapterCandidate(
                    name = it.name,
                    address = it.address,
                    transport = Transport.SPP,
                    vgate = VgateNames.isVgateClassic(it.name),
                    bonded = true,
                )
            }
            .sortedWith(compareByDescending<AdapterCandidate> { it.vgate }.thenBy { it.name })
        _candidates.value = known
        _problem.value = if (known.isEmpty()) {
            "No paired devices yet. Pair the adapter in Android Bluetooth settings first: " +
                "hold the adapter button, choose \"vLinker MC-Android\", PIN 1234."
        } else {
            null
        }
    }

    /** Starts a BLE scan. The user must accept the runtime permission first. */
    @SuppressLint("MissingPermission")
    fun startBleScan() {
        val bt = adapter
        // Permission first: every Bluetooth read below can throw without it.
        if (bt == null || !hasPermissions()) {
            _problem.value = bluetoothUnavailableReason()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_DENIED
        ) {
            _problem.value = "Bluetooth scan permission is required to find a BLE adapter."
            return
        }
        val enabled = runCatching { bt.isEnabled }.getOrDefault(false)
        if (!enabled) {
            _problem.value = "Bluetooth is switched off. Turn it on to find the adapter."
            return
        }
        stopBleScan()
        val bleScanner = runCatching { bt.bluetoothLeScanner }.getOrNull()
        if (bleScanner == null) {
            _problem.value = "This phone cannot scan for BLE devices."
            return
        }
        val found = linkedMapOf<String, AdapterCandidate>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val label = result.scanRecord?.deviceName ?: result.device?.name ?: return
                val device = result.device ?: return
                found[device.address] = AdapterCandidate(
                    name = label,
                    address = device.address,
                    transport = Transport.BLE,
                    vgate = VgateNames.isVgateBle(label),
                    bonded = false,
                )
                _candidates.value = found.values.sortedWith(
                    compareByDescending<AdapterCandidate> { it.vgate }.thenBy { it.name },
                )
            }

            override fun onScanFailed(errorCode: Int) {
                _problem.value = "BLE scan failed (code $errorCode). Try once more, then restart Bluetooth."
                _scanning.value = false
            }
        }
        bleScanner.startScan(callback)
        scanner = bleScanner
        scanCallback = callback
        _scanning.value = true
    }

    @SuppressLint("MissingPermission")
    fun stopBleScan() {
        val bleScanner = scanner
        val callback = scanCallback
        scanner = null
        scanCallback = null
        _scanning.value = false
        if (bleScanner != null && callback != null && hasPermissions()) {
            runCatching { bleScanner.stopScan(callback) }
        }
    }

    /** The BluetoothDevice for an address, or null if it is gone. */
    @SuppressLint("MissingPermission")
    fun device(address: String): BluetoothDevice? = runCatching { adapter?.getRemoteDevice(address) }.getOrNull()

    fun identityOf(candidate: AdapterCandidate): AdapterIdentity =
        AdapterIdentity(transport = candidate.transport, name = candidate.name, address = candidate.address)
}
