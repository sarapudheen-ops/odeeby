package com.odeeby.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.odeeby.app.diagnostics.DiagnosticsRepository.Snapshot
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
import com.odeeby.app.ui.terminal.TerminalState
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyTheme
import com.odeeby.app.ui.theme.OdeebyType
import com.odeeby.app.ui.theme.Space
import com.odeeby.core.obd.LinkState
import com.odeeby.core.transportbt.BluetoothSupport
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OdeebyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Odeeby.colors.background) {
                    OdeebyRoot(viewModel = viewModel())
                }
            }
        }
    }
}

/**
 * The app shell.
 *
 * Five destinations, always present in the tab bar, so nothing this app can do
 * is more than one tap away. The current tab survives configuration changes
 * because losing your place in a live diagnostic session is worse than a
 * slightly stale screen.
 */
@Composable
private fun OdeebyRoot(viewModel: AdapterViewModel) {
    var tab by rememberSaveable { mutableStateOf(AppTab.Adapter) }
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Check on first display and when returning from Bluetooth or permission settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    ObserveBluetooth(viewModel)
    LaunchedEffect(tab) {
        if (tab != AppTab.Adapter) viewModel.leaveAdapter()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refresh()
    }
    LaunchedEffect(Unit) {
        val missing = LAUNCH_PERMISSIONS.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    val connected = ui.adapter.link == LinkState.CONNECTED

    Column(
        Modifier
            .fillMaxSize()
            .background(Odeeby.colors.background),
    ) {
        OdeebyHeader(
            tab = tab,
            connected = connected,
            adapterName = ui.adapter.identity?.name,
        )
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
                    onAdapterRefresh = {
                        viewModel.refresh()
                        if (!BluetoothSupport.hasPermissions(context)) {
                            permissionLauncher.launch(BluetoothSupport.requiredPermissions().toTypedArray())
                        }
                    },
                    onNavigate = { tab = it },
                )
            }
        }
        AppTabBar(current = tab, onSelect = { tab = it })
    }
}

/** Bluetooth broadcasts can originate from a privileged process outside the system UID. */
@Composable
private fun ObserveBluetooth(viewModel: AdapterViewModel) {
    val context = LocalContext.current
    LifecycleStartEffect(context, viewModel) {
        val changes = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // Never use extras from a broadcast as permission, device or radio state.
                if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) viewModel.refresh()
            }
        }
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        val listening = try {
            ContextCompat.registerReceiver(context, changes, filter, ContextCompat.RECEIVER_EXPORTED)
            true
        } catch (_: SecurityException) {
            false // Refresh and the resume check remain available.
        }
        onStopOrDispose {
            viewModel.leaveAdapter()
            if (listening) context.unregisterReceiver(changes)
        }
    }
}

private fun openBluetoothSettings(context: Context) {
    val intent = if (BluetoothSupport.hasPermissions(context)) {
        Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    }
    try {
        context.startActivity(intent)
    } catch (_: RuntimeException) {
        Toast.makeText(context, "Check Bluetooth and app permissions in Android settings.", Toast.LENGTH_LONG).show()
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
                modifier = Modifier.widthIn(max = 140.dp),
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
    onAdapterRefresh: () -> Unit,
    onNavigate: (AppTab) -> Unit,
) {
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
                onRefresh = onAdapterRefresh,
                onScan = viewModel::scan,
                onSettings = { openBluetoothSettings(context) },
                onConnect = viewModel::connect,
                onDisconnect = viewModel::disconnect,
                onSelfTest = {
                    onNavigate(AppTab.SelfTest)
                    viewModel.runSelfTest()
                },
                onTerminal = { onNavigate(AppTab.Terminal) },
                onVehicle = { onNavigate(AppTab.Vehicle) },
                onDatabase = { onNavigate(AppTab.Database) },
            ),
        )
        AppTab.Vehicle -> VehicleTab(viewModel, ui, onNavigate)
        AppTab.Terminal -> {
            val transcript by viewModel.terminal.collectAsStateWithLifecycle()
            val sessionId = ui.adapter.sessionId.takeIf { connected }
            TerminalScreen(
                state = transcript.takeIf { sessionId != null && it.sessionId == sessionId } ?: TerminalState(),
                testing = ui.selfTestRunning,
                actions = TerminalActions(
                    onSend = { viewModel.sendTerminalLine(sessionId, it) },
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
            problem = ui.adapter.lastError ?: ui.problem.takeIf { connected },
        )
        AppTab.Database -> DatabaseScreen(onBack = { onNavigate(AppTab.Adapter) })
    }
}

@Composable
private fun VehicleTab(viewModel: AdapterViewModel, ui: AdapterUiState, onNavigate: (AppTab) -> Unit) {
    val snapshot by viewModel.diagnostics.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sessionId = ui.adapter.sessionId.takeIf { ui.adapter.link == LinkState.CONNECTED }
    val refresh = remember(sessionId) { Channel<Unit>(Channel.CONFLATED) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lifecycle, sessionId, ui.selfTestRunning) {
        if (sessionId == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Expire old gauges even during a slow scan or a self-test.
            launch {
                while (true) {
                    now = System.currentTimeMillis()
                    delay(1_000)
                }
            }
            if (!ui.selfTestRunning) {
                launch {
                    while (refresh.receiveCatching().isSuccess) viewModel.readVehicle()
                }
                val previous = viewModel.diagnostics.value
                if (previous.sessionId != sessionId || !previous.scanAttempted) viewModel.readVehicle()
                while (true) {
                    delay(POLL_INTERVAL_MS)
                    viewModel.pollLive()
                }
            }
        }
    }
    // The two StateFlows can deliver a new connection and an old snapshot in
    // successive frames. Never draw evidence from the other generation.
    val sameVehicle = sessionId != null && sessionId == snapshot.sessionId
    VehicleScreen(
        snapshot = if (sameVehicle) snapshot.fresh(maxOf(now, System.currentTimeMillis())) else Snapshot(),
        connected = sessionId != null,
        actions = VehicleActions(
            onRefresh = { if (!ui.selfTestRunning) refresh.trySend(Unit) },
            onBack = { onNavigate(AppTab.Adapter) },
        ),
        busLabel = ui.adapter.protocol?.displayName,
        paused = ui.selfTestRunning,
    )
}

private const val POLL_INTERVAL_MS = 2_000L

internal val LAUNCH_PERMISSIONS: List<String> = buildList {
    addAll(BluetoothSupport.requiredPermissions())
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}
