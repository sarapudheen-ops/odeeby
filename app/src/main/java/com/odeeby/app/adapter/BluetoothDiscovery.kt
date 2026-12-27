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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

internal fun mergeAdapterCandidates(
    bonded: List<AdapterCandidate>,
    ble: Collection<AdapterCandidate>,
): List<AdapterCandidate> = (bonded + ble)
    .distinctBy { it.transport to it.address }
    .sortedWith(compareByDescending<AdapterCandidate> { it.vgate }.thenBy { it.name })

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
    private var bondedCandidates = emptyList<AdapterCandidate>()
    private val bleCandidates = linkedMapOf<String, AdapterCandidate>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scanTimeout: Job? = null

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

    /** Android 12+ gates adapter state behind BLUETOOTH_CONNECT. */
    private fun canReadAdapterState(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

    /**
     * BLE scanning is not gated by BLUETOOTH_SCAN before Android 12; those
     * releases need location permission instead. Checking the modern constant
     * on an older phone made every scan fail before it started.
     */
    private fun canStartBleScan(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.BLUETOOTH_SCAN,
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** True when Bluetooth exists and is switched on. */
    fun bluetoothReady(): Boolean = canReadAdapterState() && adapter?.isEnabled == true

    fun bluetoothUnavailableReason(): String? = when {
        adapter == null -> "This phone reports no Bluetooth adapter."
        !hasPermissions() -> "Bluetooth permission is needed to list adapters."
        !canReadAdapterState() -> "Bluetooth permission is needed to list adapters."
        adapter?.isEnabled != true -> "Bluetooth is switched off. Turn it on to find the adapter."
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
        bondedCandidates = bonded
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
        publishCandidates()
        _problem.value = if (_candidates.value.isEmpty()) {
            "No paired devices yet. Pair the adapter in Android Bluetooth settings first: " +
                "hold the adapter button, choose \"vLinker MC-Android\", PIN 1234."
        } else {
            null
        }
    }

    private fun publishCandidates() {
        _candidates.value = mergeAdapterCandidates(bondedCandidates, bleCandidates.values)
    }

    /** Starts a BLE scan. The user must accept the runtime permission first. */
    @SuppressLint("MissingPermission")
    fun startBleScan() {
        val bt = adapter
        if (bt == null || !bluetoothReady() || !canStartBleScan()) {
            _problem.value = bluetoothUnavailableReason()
                ?: "Bluetooth scan permission is required to find a BLE adapter."
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        stopBleScan()
        bleCandidates.clear()
        publishCandidates()
        _problem.value = null
        val bleScanner = bt.bluetoothLeScanner
        if (bleScanner == null) {
            _problem.value = "This phone cannot scan for BLE devices."
            return
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val label = result.scanRecord?.deviceName ?: result.device?.name ?: return
                val device = result.device ?: return
                bleCandidates[device.address] = AdapterCandidate(
                    name = label,
                    address = device.address,
                    transport = Transport.BLE,
                    vgate = VgateNames.isVgateBle(label),
                    bonded = false,
                )
                publishCandidates()
                _problem.value = null
            }

            override fun onScanFailed(errorCode: Int) {
                stopBleScan()
                _problem.value = "BLE scan failed (code $errorCode). Try once more, then restart Bluetooth."
            }
        }
        bleScanner.startScan(callback)
        scanner = bleScanner
        scanCallback = callback
        _scanning.value = true
        scanTimeout = scope.launch {
            delay(SCAN_DURATION_MS)
            stopBleScan()
        }
    }

    @SuppressLint("MissingPermission")
    fun stopBleScan() {
        scanTimeout?.cancel()
        scanTimeout = null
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

    companion object {
        private const val SCAN_DURATION_MS = 15_000L
    }
}
