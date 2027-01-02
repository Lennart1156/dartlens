package dev.dartlens.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsScore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.service.ScannerService
import androidx.compose.runtime.DisposableEffect

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as DartLensApp
        setContent { DartLensRoot(app) }
    }
}

private val ROUTES = listOf("home", "scan", "game", "stats", "settings", "history", "diagnostics", "network")

@Composable
private fun DartLensRoot(app: DartLensApp) {
    var route by remember { mutableStateOf("home") }
    val theme by app.themeFlow.collectAsState()
    val accentName by app.accentFlow.collectAsState()
    val density by app.densityFlow.collectAsState()
    val state by app.coordinator.state.collectAsState()
    val game by app.coordinator.game.collectAsState()
    val serverRunning by app.serverRunning.collectAsState()
    val port by app.serverPort.collectAsState()
    val context = LocalContext.current
    val view = LocalView.current
    val palette = if (theme == "light" || (theme == "system" && !androidx.compose.foundation.isSystemInDarkTheme())) LightPalette else DarkPalette
    val accent = accentColor(accentName)

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val cam = result[Manifest.permission.CAMERA] ?: (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        app.coordinator.setCameraGranted(cam)
        if (cam) ScannerService.start(context) else app.errorMessage.value = "Camera permission is required for the scanner. Manual scoring still works."
    }
    val startScan = {
        val needed = ArrayList<String>()
        needed.add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        permissionLauncher.launch(needed.toTypedArray())
    }
    val stopScan = { ScannerService.stop(context); app.coordinator.setScanning(false) }

    LaunchedEffect(Unit) {
        app.themeFlow.value = app.settings.theme
        app.accentFlow.value = app.settings.accent
        app.densityFlow.value = app.settings.density
        app.coordinator.refreshGame()
    }
    LaunchedEffect(app.settings.keepScreenOn) { view.keepScreenOn = app.settings.keepScreenOn }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) app.coordinator.refreshGame() }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    DartLensTheme(theme, accentName) {
        val pal = LocalPalette.current
        val baseDensity = androidx.compose.ui.platform.LocalDensity.current
        val scaledDensity = if (density == "compact") androidx.compose.ui.unit.Density(baseDensity.density * 1.1f, baseDensity.fontScale * 0.94f) else baseDensity
        CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides scaledDensity) {
        val errorText by app.errorMessage.collectAsState()
        Column(Modifier.fillMaxSize().background(pal.bg)) {
            errorText?.let { err ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(err, color = pal.bad, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { app.errorMessage.value = null }) { Text("Dismiss", fontSize = 11.sp) }
                }
            }
            Box(Modifier.weight(1f)) {
        val navColors = NavigationBarItemDefaults.colors(
            selectedIconColor = accent, selectedTextColor = accent,
            indicatorColor = accent.copy(alpha = 0.16f),
            unselectedIconColor = pal.muted, unselectedTextColor = pal.muted
        )
        val selectedTab = when (route) {
            "home" -> 0
            "scan" -> 1
            "game" -> 2
            "stats" -> 3
            else -> 4
        }
        Scaffold(
            containerColor = pal.bg,
            bottomBar = {
                Column {
                    HorizontalDivider(color = pal.line)
                    NavigationBar(containerColor = pal.panel, tonalElevation = 0.dp) {
                        NavigationBarItem(selected = selectedTab == 0, onClick = { route = "home" }, icon = { Icon(Icons.Filled.Home, null) }, label = { Text("Home", fontSize = 11.sp) }, colors = navColors)
                        NavigationBarItem(selected = selectedTab == 1, onClick = { route = "scan" }, icon = { Icon(Icons.Filled.CenterFocusStrong, null) }, label = { Text("Scan", fontSize = 11.sp) }, colors = navColors)
                        NavigationBarItem(selected = selectedTab == 2, onClick = { route = "game" }, icon = { Icon(Icons.Filled.SportsScore, null) }, label = { Text("Game", fontSize = 11.sp) }, colors = navColors)
                        NavigationBarItem(selected = selectedTab == 3, onClick = { route = "stats" }, icon = { Icon(Icons.Filled.BarChart, null) }, label = { Text("Stats", fontSize = 11.sp) }, colors = navColors)
                        NavigationBarItem(selected = selectedTab == 4, onClick = { route = "settings" }, icon = { Icon(Icons.Filled.Settings, null) }, label = { Text("Settings", fontSize = 11.sp) }, colors = navColors)
                    }
                }
            }
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when (route) {
                    "home" -> DashboardTab(
                        app, state, game, serverRunning, port,
                        onOpenScan = { route = "scan" }, onOpenGame = { route = "game" }, onOpenStats = { route = "stats" },
                        onOpenHistory = { route = "history" }, onOpenDiagnostics = { route = "diagnostics" },
                        onOpenNetwork = { route = "network" }, onOpenCalibration = { route = "scan" }, onOpenSettings = { route = "settings" }
                    )
                    "scan" -> ScanTab(app, state, game, onOpenGame = { route = "game" }, onStartScan = startScan, onStopScan = stopScan)
                    "game" -> GameTab(app, game)
                    "stats" -> StatsTab(app, onOpenHistory = { route = "history" })
                    "history" -> HistoryScreen(app, onBack = { route = "home" })
                    "diagnostics" -> DiagnosticsScreen(app, state, onBack = { route = "settings" })
                    "network" -> NetworkScreen(app, state, serverRunning, port, onBack = { route = "settings" })
                    else -> SettingsTab(
                        app, state, serverRunning, port,
                        onOpenDiagnostics = { route = "diagnostics" }, onOpenNetwork = { route = "network" }, onOpenHistory = { route = "history" }
                    )
                }
            }
        }
        }
        }
    }
}


}
