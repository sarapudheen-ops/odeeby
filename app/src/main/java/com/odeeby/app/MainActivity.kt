package com.odeeby.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.odeeby.app.ui.adapter.AdapterActions
import com.odeeby.app.ui.adapter.AdapterList
import com.odeeby.app.ui.adapter.AdapterScreen
import com.odeeby.app.ui.adapter.AdapterUiState
import com.odeeby.app.ui.adapter.AdapterViewModel
import com.odeeby.app.ui.adapter.SelfTestScreen
import com.odeeby.app.ui.components.AppTab
import com.odeeby.app.ui.components.AppTabBar
import com.odeeby.app.ui.components.StatusChip
import com.odeeby.app.ui.components.Tone
import com.odeeby.app.ui.database.DatabaseScreen
import com.odeeby.app.ui.diagnostics.VehicleActions
import com.odeeby.app.ui.diagnostics.VehicleScreen
import com.odeeby.app.ui.terminal.TerminalActions
import com.odeeby.app.ui.terminal.TerminalScreen
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyTheme
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        Log.i(STARTUP_TAG, "diagnostic-v1: onCreate entered")
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Log.i(STARTUP_TAG, "diagnostic-v1: installing Compose content")
        setContent {
            Log.i(STARTUP_TAG, "diagnostic-v1: content lambda entered")
            OdeebyTheme {
                Log.i(STARTUP_TAG, "diagnostic-v1: theme entered")
                Surface(modifier = Modifier.fillMaxSize(), color = Odeeby.colors.background) {
                    Log.i(STARTUP_TAG, "diagnostic-v1: before app content")
                    OdeebyAppContent()
                    Log.i(STARTUP_TAG, "diagnostic-v1: after app content")
                }
            }
        }
        Log.i(STARTUP_TAG, "diagnostic-v1: setContent returned")
    }
}

/**
 * The app shell. This name must not collide with the [OdeebyApp] Application
 * constructor: calling that constructor instead of this composable renders only
 * the background Surface and no controls.
 *
 * Five destinations, always present in the tab bar, so nothing this app can do
 * is more than one tap away. The current tab survives configuration changes
 * because losing your place in a live diagnostic session is worse than a
 * slightly stale screen.
 */
@Composable
private fun OdeebyAppContent(viewModel: AdapterViewModel = viewModel()) {
    Log.i(STARTUP_TAG, "diagnostic-v1: app content entered")
    var tab by rememberSaveable { mutableStateOf(AppTab.Adapter) }
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    Log.i(STARTUP_TAG, "diagnostic-v1: UI state collected")
    val context = LocalContext.current

    // Opening the Vehicle tab starts the identity/DTC read once per opening,
    // whether the mechanic arrives through the tab bar or the adapter screen's
    // Vehicle button. The trigger is the navigation event itself, not the
    // composition, so rotating the device while the tab is already open fires
    // no navigation and cannot start a second read.
    val openTab: (AppTab) -> Unit = { next ->
        if (next == AppTab.Vehicle && tab != AppTab.Vehicle) viewModel.readVehicle()
        tab = next
    }

    // Android 12+ needs BLUETOOTH_SCAN/CONNECT; older versions need location
    // to enumerate nearby devices. Ask once, then refresh the list.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refresh()
    }
    LaunchedEffect(Unit) {
        val missing = BLUETOOTH_PERMISSIONS.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val connected = ui.adapter.link == LinkState.CONNECTED

    Column(
        Modifier
            .fillMaxSize()
            .background(Odeeby.colors.background),
    ) {
        Log.i(STARTUP_TAG, "diagnostic-v1: before header")
        OdeebyHeader(
            tab = tab,
            connected = connected,
            adapterName = ui.adapter.identity?.name,
        )
        Log.i(STARTUP_TAG, "diagnostic-v1: after header")
        Box(Modifier.weight(1f)) {
            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                },
                label = "screen",
            ) { current ->
                TabContent(
                    tab = current,
                    viewModel = viewModel,
                    ui = ui,
                    onNavigate = openTab,
                )
            }
        }
        AppTabBar(current = tab, onSelect = openTab)
    }
}

/**
 * The header is the one piece of chrome every screen shares: where you are,
 * and whether the car is currently talking. It replaces five duplicated
 * titles and five duplicated Back buttons.
 */
@Composable
private fun OdeebyHeader(
    tab: AppTab,
    connected: Boolean,
    adapterName: String?,
) {
    Log.i(STARTUP_TAG, "diagnostic-v1: header entered for ${tab.label}")
    val statusPadding = WindowInsets.statusBars.asPaddingValues()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = statusPadding.calculateTopPadding()),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Space.gutter, end = Space.gutter, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "ODEEBY",
                    style = OdeebyType.wordmark,
                    color = Odeeby.colors.primary,
                )
                Text(
                    text = tab.label,
                    style = OdeebyType.screenTitle,
                    color = Odeeby.colors.text,
                )
            }
            Spacer(Modifier.width(Space.card))
            StatusChip(
                label = when {
                    connected -> adapterName ?: "Connected"
                    else -> "No adapter"
                },
                tone = if (connected) Tone.Ok else Tone.Neutral,
                dot = connected,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.gutter)
                .height(1.dp)
                .background(Odeeby.colors.outlineSoft),
        )
    }
}

/**
 * Routes the current tab to its screen.
 *
 * Each screen owns its own layout and scrolling; this function only wires
 * state in and callbacks out, so a screen can be exercised in a test without
 * the shell.
 */
@Composable
private fun TabContent(
    tab: AppTab,
    viewModel: AdapterViewModel,
    ui: AdapterUiState,
    onNavigate: (AppTab) -> Unit,
) {
    Log.i(STARTUP_TAG, "diagnostic-v1: tab content entered for ${tab.label}")
    val context = LocalContext.current
    val connected = ui.adapter.link == LinkState.CONNECTED
    when (tab) {
        AppTab.Adapter -> AdapterScreen(
            state = ui.adapter,
            list = AdapterList(
                candidates = ui.candidates,
                scanning = ui.scanning,
                problem = ui.problem,
                bluetoothReady = ui.bluetoothReady,
            ),
            busy = ui.busy,
            actions = AdapterActions(
                onRefresh = viewModel::refresh,
                onScan = viewModel::scan,
                onConnect = viewModel::connect,
                onDisconnect = viewModel::disconnect,
                onSelfTest = viewModel::runSelfTest,
                onTerminal = { onNavigate(AppTab.Terminal) },
                onVehicle = { onNavigate(AppTab.Vehicle) },
                onDatabase = { onNavigate(AppTab.Database) },
                onPermissions = {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    )
                    context.startActivity(intent)
                },
            ),
        )
        AppTab.Vehicle -> {
            val snapshot by viewModel.diagnostics.collectAsStateWithLifecycle()
            // Refresh the fast values every two seconds while the screen is
            // actually in front of the mechanic.
            LaunchedEffect(tab, connected) {
                if (connected) {
                    while (true) {
                        delay(POLL_INTERVAL_MS)
                        viewModel.pollLive()
                    }
                }
            }
            VehicleScreen(
                snapshot = snapshot,
                connected = connected,
                actions = VehicleActions(
                    onRefresh = { viewModel.readVehicle() },
                    onBack = { onNavigate(AppTab.Adapter) },
                ),
                busLabel = ui.adapter.protocol?.displayName,
            )
        }
        AppTab.Terminal -> {
            val lines by viewModel.terminal.collectAsStateWithLifecycle()
            TerminalScreen(
                lines = lines,
                connected = connected,
                actions = TerminalActions(
                    onSend = viewModel::sendTerminalLine,
                    onClear = viewModel::clearTerminal,
                ),
            )
        }
        AppTab.SelfTest -> SelfTestScreen(
            report = ui.report,
            running = ui.selfTestRunning,
            progress = ui.selfTestProgress,
            onRun = viewModel::runSelfTest,
            connected = connected,
            problem = ui.problem,
        )
        AppTab.Database -> DatabaseScreen(connected = connected)
    }
}

private const val STARTUP_TAG = "OdeebyStartup"
private const val POLL_INTERVAL_MS = 2_000L

internal fun bluetoothPermissionsFor(sdkInt: Int): List<String> = buildList {
    if (sdkInt >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (sdkInt < Build.VERSION_CODES.Q) add(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}

private val BLUETOOTH_PERMISSIONS: List<String>
    get() = bluetoothPermissionsFor(Build.VERSION.SDK_INT)
