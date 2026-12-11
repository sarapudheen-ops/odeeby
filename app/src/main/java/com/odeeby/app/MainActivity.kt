package com.odeeby.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.odeeby.app.ui.adapter.AdapterActions
import com.odeeby.app.ui.adapter.AdapterList
import com.odeeby.app.ui.adapter.AdapterScreen
import com.odeeby.app.ui.adapter.AdapterViewModel
import com.odeeby.app.ui.adapter.SelfTestScreen
import com.odeeby.app.ui.database.DatabaseScreen
import com.odeeby.app.ui.diagnostics.VehicleActions
import com.odeeby.app.ui.diagnostics.VehicleScreen
import com.odeeby.app.ui.terminal.TerminalActions
import com.odeeby.app.ui.terminal.TerminalScreen
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OdeebyTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    OdeebyRoot()
                }
            }
        }
    }
}

private enum class Screen { ADAPTER, VEHICLE, SELF_TEST, TERMINAL, DATABASE }

/**
 * The first screen the user sees. Shows the last crash report (debug builds
 * only) so a startup failure is visible instead of a blank screen, then the
 * normal app.
 */
@Composable
private fun OdeebyRoot() {
    val context = LocalContext.current
    var crashReport by remember {
        mutableStateOf(if (BuildConfig.DEBUG) CrashReporter.lastCrash(context) else null)
    }
    val report = crashReport
    if (report != null) {
        CrashScreen(
            report = report,
            onDismiss = {
                CrashReporter.clear(context)
                crashReport = null
            },
        )
    } else {
        OdeebyShell()
    }
}

/** The last crash, shown once so the owner can copy and share it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CrashScreen(report: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Scaffold(
        topBar = { TopAppBar(title = { Text("Odeeby crashed last time") }) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "The app stopped because of an error. The details below were saved so you can share them.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { clipboard.setText(AnnotatedString(report)) }) {
                        Text("Copy")
                    }
                    Button(onClick = onDismiss) { Text("Dismiss") }
                }
            }
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = report,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OdeebyShell(viewModel: AdapterViewModel = viewModel()) {
    var screen by remember { mutableStateOf(Screen.ADAPTER) }
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Android 12+ needs BLUETOOTH_SCAN/CONNECT; older versions need location
    // to enumerate nearby devices. Ask once when the screen opens.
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (screen) {
                            Screen.ADAPTER -> "Odeeby"
                            Screen.VEHICLE -> "Vehicle"
                            Screen.SELF_TEST -> "Self-test"
                            Screen.TERMINAL -> "Raw terminal"
                            Screen.DATABASE -> "Vehicle database"
                        },
                    )
                },
            )
        },
    ) { padding ->
        ScreenBody(screen = screen, viewModel = viewModel, modifier = Modifier.padding(padding)) {
            screen = it
        }
    }
}

/**
 * Draws the current screen.
 *
 * Split out of [OdeebyShell] so the navigation shell stays short; each screen
 * owns its own layout and this function only routes.
 */
@Composable
private fun ScreenBody(
    screen: Screen,
    viewModel: AdapterViewModel,
    modifier: Modifier,
    onNavigate: (Screen) -> Unit,
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    when (screen) {
        Screen.ADAPTER -> AdapterScreen(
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
                onSelfTest = {
                    onNavigate(Screen.SELF_TEST)
                    viewModel.runSelfTest()
                },
                onTerminal = { onNavigate(Screen.TERMINAL) },
                onVehicle = {
                    onNavigate(Screen.VEHICLE)
                    viewModel.readVehicle()
                },
                onDatabase = { onNavigate(Screen.DATABASE) },
            ),
            modifier = modifier,
        )
        Screen.VEHICLE -> {
            val snapshot by viewModel.diagnostics.collectAsStateWithLifecycle()
            val live = ui.adapter.link == LinkState.CONNECTED
            // Refresh the fast values every two seconds while the screen is
            // actually in front of the mechanic.
            LaunchedEffect(screen, live) {
                while (live) {
                    delay(2_000)
                    viewModel.pollLive()
                }
            }
            VehicleScreen(
                snapshot = snapshot,
                connected = live,
                actions = VehicleActions(
                    onRefresh = viewModel::readVehicle,
                    onBack = { onNavigate(Screen.ADAPTER) },
                ),
                modifier = modifier,
            )
        }
        Screen.TERMINAL -> {
            val lines by viewModel.terminal.collectAsStateWithLifecycle()
            TerminalScreen(
                lines = lines,
                connected = ui.adapter.link == LinkState.CONNECTED,
                actions = TerminalActions(
                    onSend = viewModel::sendTerminalLine,
                    onClear = viewModel::clearTerminal,
                ),
                modifier = modifier,
            )
        }
        Screen.SELF_TEST -> SelfTestScreen(
            report = ui.report,
            running = ui.selfTestRunning,
            progress = ui.selfTestProgress,
            onRun = viewModel::runSelfTest,
            onBack = { onNavigate(Screen.ADAPTER) },
            modifier = modifier,
        )
        Screen.DATABASE -> DatabaseScreen(
            onBack = { onNavigate(Screen.ADAPTER) },
            modifier = modifier,
        )
    }
}

private val BLUETOOTH_PERMISSIONS: List<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private val OdeebyDark = darkColorScheme(
    primary = Color(0xFF8FD3FF),
    secondary = Color(0xFFB7C9D9),
    tertiary = Color(0xFFFFB59A),
)

private val OdeebyLight = lightColorScheme(
    primary = Color(0xFF00658E),
    secondary = Color(0xFF4F616E),
    tertiary = Color(0xFF9A4522),
)

@Composable
fun OdeebyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) OdeebyDark else OdeebyLight,
        content = content,
    )
}
