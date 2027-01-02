package dev.dartlens.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.data.StatsRepository
import dev.dartlens.app.scan.GameView
import dev.dartlens.app.scan.ScanUiState
import dev.dartlens.core.game.CareerStats
import dev.dartlens.core.game.GameConfig
import dev.dartlens.core.game.GameMode
import dev.dartlens.core.game.MatchSummary
import dev.dartlens.core.game.PracticeDrill
import dev.dartlens.core.game.StatsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

val WIDGET_IDS = listOf("quickstart", "resume", "scanner", "preview", "calibration", "server", "devices", "recent", "stats", "health")
private val WIDGET_NAMES = mapOf(
    "quickstart" to "Quick Start Match", "resume" to "Resume Match", "scanner" to "Scanner Status",
    "preview" to "Camera Preview", "calibration" to "Calibration Status", "server" to "Server Status",
    "devices" to "Connected Devices", "recent" to "Recent Matches", "stats" to "Player Statistics", "health" to "Scanner Health"
)

fun parseWidgetCsv(raw: String): List<String> {
    val wanted = raw.split(",").map { it.trim() }.filter { it in WIDGET_IDS }
    return (wanted + WIDGET_IDS).distinct()
}

/** Overall scanner health from the live state. Returns label, score and the reasons. */
fun scannerHealth(s: ScanUiState): Triple<String, Int, List<String>> {
    var score = 100
    val notes = ArrayList<String>()
    if (!s.calibrated) { score -= 35; notes.add("Not calibrated") } else if (s.calibrationQuality < 0.55) { score -= 20; notes.add("Low calibration quality") }
    if (s.cameraMoved) { score -= 30; notes.add("Camera moved") }
    if (s.scanning && s.cameraFps > 0 && s.processingFps < 8.0) { score -= 15; notes.add("Low processing FPS") }
    if (s.thermal in setOf("severe", "critical", "emergency", "shutdown")) { score -= 20; notes.add("Device is hot (${s.thermal})") }
    if (s.scanning && s.lastProcessMs > 45.0) { score -= 10; notes.add("High latency") }
    if (s.lastConfidence > 0 && s.lastConfidence < 0.6) { score -= 10; notes.add("Recent detection had low confidence") }
    score = score.coerceIn(0, 100)
    val label = when { score >= 80 -> "Healthy"; score >= 55 -> "Check"; else -> "Needs attention" }
    return Triple(label, score, notes)
}

@Composable
fun DashboardTab(
    app: DartLensApp, state: ScanUiState, game: GameView?, serverRunning: Boolean, port: Int,
    onOpenScan: () -> Unit, onOpenGame: () -> Unit, onOpenStats: () -> Unit, onOpenHistory: () -> Unit,
    onOpenDiagnostics: () -> Unit, onOpenNetwork: () -> Unit, onOpenCalibration: () -> Unit, onOpenSettings: () -> Unit
) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var order by remember { mutableStateOf(parseWidgetCsv(app.settings.dashboardWidgets)) }
    var hidden by remember { mutableStateOf(app.settings.dashboardHidden.split(",").map { it.trim() }.filter { it in WIDGET_IDS }.toSet()) }
    var summaries by remember { mutableStateOf(emptyList<MatchSummary>()) }
    var career by remember { mutableStateOf(emptyList<CareerStats>()) }
    var recentThrows by remember { mutableStateOf(0) }
    var refreshTick by remember { mutableStateOf(0) }
    var resumable by remember { mutableStateOf(false) }

    fun persist() {
        app.settings.dashboardWidgets = order.joinToString(",")
        app.settings.dashboardHidden = hidden.joinToString(",")
    }

    LaunchedEffect(game?.id, game?.throws?.size, refreshTick) {
        val loaded = withContext(Dispatchers.IO) {
            val games = app.db.games().listNow()
            val throws = app.db.games().allThrowsNow()
            val matches = StatsRepository.recordedMatches(games, throws)
            Triple(StatsEngine.summaries(matches).take(4), StatsEngine.career(matches), throws.size to games.any { !it.finished })
        }
        summaries = loaded.first; career = loaded.second; recentThrows = loaded.third.first; resumable = loaded.third.second
    }
    val devices = app.server.activeClients()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(10.dp).background(accent, CircleShape))
                    Text("DartLens", fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, color = pal.text)
                    Text("3.0", color = pal.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                Text("Dart scanner dashboard", color = pal.muted, fontSize = 12.sp)
            }
            TextButton(onClick = { editing = !editing }) { Text(if (editing) "Done" else "Customize") }
        }
        if (editing) {
            PanelCard {
                Text("Dashboard widgets", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = pal.text)
                Text("Use the arrows to reorder and the switch to hide a widget. The order is saved and shared with the web dashboard.", color = pal.muted, fontSize = 11.sp)
                Spacer(Modifier.height(6.dp))
                order.forEachIndexed { i, id ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(WIDGET_NAMES[id] ?: id, fontSize = 12.sp, color = pal.text, modifier = Modifier.weight(1f))
                        TextButton(onClick = { if (i > 0) { val m = order.toMutableList(); val t = m.removeAt(i); m.add(i - 1, t); order = m; persist() } }, enabled = i > 0) { Text("▲") }
                        TextButton(onClick = { if (i < order.size - 1) { val m = order.toMutableList(); val t = m.removeAt(i); m.add(i + 1, t); order = m; persist() } }, enabled = i < order.size - 1) { Text("▼") }
                        Switch(checked = id !in hidden, onCheckedChange = { vis -> hidden = if (vis) hidden - id else hidden + id; persist() })
                    }
                }
                OutlinedButton(onClick = { order = WIDGET_IDS; hidden = emptySet(); persist() }) { Text("Reset layout") }
            }
        }
        message?.let { Text(it, color = accent, fontSize = 12.sp) }

        for (id in order) {
            if (id in hidden) continue
            when (id) {
                "quickstart" -> QuickStartCard(app, onStarted = { msg -> message = msg; if (app.coordinator.game.value != null) onOpenGame() })
                "resume" -> {
                    if (resumable || game != null) {
                        PanelCard {
                            CardTitle("Resume Match", trailing = { if (game != null && !game.finished) StatusChip("In progress", accent) })
                            Text(
                                if (game != null) "${game.config.mode.displayName} · ${game.config.playerNames.joinToString(" vs ")} · ${game.throws.size} throws"
                                else "There is an unfinished match stored on this phone.",
                                color = pal.muted, fontSize = 12.sp
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { message = app.coordinator.resumeGame(); onOpenGame() }, shape = RoundedCornerShape(10.dp)) { Text("Resume") }
                                OutlinedButton(onClick = onOpenGame) { Text("Open Game") }
                            }
                        }
                    }
                }
                "scanner" -> PanelCard(onClick = onOpenScan) {
                    CardTitle("Scanner Status", trailing = {
                        StatusChip(
                            when { state.scanning && state.cameraMoved -> "Camera moved"; state.scanning -> "Scanning"; else -> "Off" },
                            when { state.scanning && !state.cameraMoved -> accent; state.scanning -> pal.warn; else -> pal.muted }
                        )
                    })
                    InfoRow("Camera", if (state.scanning) "Live ${state.frameWidth}x${state.frameHeight}" else "Off")
                    InfoRow("Camera FPS", "%.1f".format(Locale.US, state.cameraFps))
                    InfoRow("Processing FPS", "%.1f".format(Locale.US, state.processingFps) + (if (state.skippedFrames > 0) " · ${state.skippedFrames} frames skipped" else ""))
                    InfoRow("Latency", "%.1f ms".format(Locale.US, state.lastProcessMs))
                    if (state.lastEvent.isNotEmpty()) Text(state.lastEvent, color = pal.muted, fontSize = 11.sp)
                }
                "preview" -> PanelCard(onClick = onOpenScan) {
                    CardTitle("Camera Preview", trailing = { StatusChip(if (state.scanning) "Live" else "Off", if (state.scanning) accent else pal.muted) })
                    Spacer(Modifier.height(6.dp))
                    CameraPreview(app, state, Modifier.fillMaxWidth().aspectRatio(16f / 9f), showGuide = app.settings.showGuide)
                }
                "calibration" -> PanelCard(onClick = onOpenCalibration) {
                    CardTitle("Calibration Status", trailing = {
                        StatusChip(if (state.calibrated) "${(state.calibrationQuality * 100).roundToInt()}%" else "None", if (state.calibrated && state.calibrationQuality >= 0.55) accent else pal.warn)
                    })
                    Text(if (state.calibrated) state.calibrationName else "No calibration yet", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = pal.text)
                    if (state.calibrated) {
                        InfoRow("Quality", "${(state.calibrationQuality * 100).roundToInt()} %")
                        InfoRow("Lens distortion", "k1 ${"%.2f".format(Locale.US, state.distortionK1)}, k2 ${"%.2f".format(Locale.US, state.distortionK2)}")
                        if (state.cameraMoved) Text("Camera moved: recalibrate before scoring.", color = pal.warn, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    } else Text("Start the camera and run Auto-calibrate.", color = pal.muted, fontSize = 12.sp)
                }
                "health" -> {
                    val (label, score, notes) = scannerHealth(state)
                    val color = when { score >= 80 -> pal.good; score >= 55 -> pal.warn; else -> pal.bad }
                    PanelCard(onClick = onOpenDiagnostics) {
                        CardTitle("Scanner Health", trailing = { StatusChip("$label · $score", color) })
                        Box(Modifier.fillMaxWidth().height(8.dp).background(pal.panel2, RoundedCornerShape(4.dp))) {
                            Box(Modifier.fillMaxWidth(score / 100f).height(8.dp).background(color, RoundedCornerShape(4.dp)))
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(if (notes.isEmpty()) "All checks pass. Open diagnostics for details." else notes.joinToString(" · "), color = pal.muted, fontSize = 11.sp)
                    }
                }
                "server" -> PanelCard(onClick = onOpenNetwork) {
                    CardTitle("Server Status", trailing = { StatusChip(if (serverRunning) "Running :$port" else "Stopped", if (serverRunning) accent else pal.muted) })
                    val urls = remember(serverRunning, port) { dev.dartlens.app.server.LanAddress.candidates().map { "http://$it:$port" } }
                    if (serverRunning) {
                        if (urls.isEmpty()) Text("Connect to Wi-Fi to get a LAN address", color = pal.warn, fontSize = 12.sp)
                        urls.forEach { Text(it, color = accent, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) }
                        Text("Open in any browser on the same Wi-Fi. No app needed.", color = pal.muted, fontSize = 11.sp)
                    } else Text("LAN server is off. Start it in Settings or from the Network screen.", color = pal.muted, fontSize = 12.sp)
                }
                "devices" -> PanelCard(onClick = onOpenNetwork) {
                    CardTitle("Connected Devices", trailing = { StatusChip("${devices.size}", if (devices.isEmpty()) pal.muted else accent) })
                    if (devices.isEmpty()) Text("No device connected.", color = pal.muted, fontSize = 12.sp)
                    devices.take(4).forEach { d -> InfoRow(d["name"] as? String ?: "Device", "${d["address"]} · ${d["permission"]}") }
                }
                "recent" -> PanelCard(onClick = onOpenHistory) {
                    CardTitle("Recent Matches", trailing = { TextButton(onClick = onOpenHistory) { Text("All", fontSize = 12.sp) } })
                    if (summaries.isEmpty()) Text("No matches recorded yet. Start a quick match above.", color = pal.muted, fontSize = 12.sp)
                    summaries.forEach { s ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(GameMode.valueOf(s.modeName).displayName, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = pal.text, modifier = Modifier.weight(1f))
                                Text(SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(s.createdAtMs)), color = pal.muted, fontSize = 10.sp)
                            }
                            Text(s.playerNames.joinToString(" vs ") + " · ${s.throwCount} throws" + (s.winnerName?.let { " · winner $it" } ?: if (s.finished) "" else " · in progress"), color = pal.muted, fontSize = 11.sp)
                        }
                    }
                }
                "stats" -> PanelCard(onClick = onOpenStats) {
                    CardTitle("Player Statistics", trailing = { TextButton(onClick = onOpenStats) { Text("Details", fontSize = 12.sp) } })
                    if (career.isEmpty()) Text("Statistics appear after recorded matches.", color = pal.muted, fontSize = 12.sp)
                    career.take(3).forEach { c ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(c.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = pal.text)
                                Text("${c.matchesPlayed} matches · win ${c.winRate.roundToInt()}% · checkout ${c.highestCheckout}", color = pal.muted, fontSize = 11.sp)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("%.1f".format(Locale.US, c.threeDartAverage), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = accent)
                                Text("3-dart avg", color = pal.muted, fontSize = 10.sp)
                            }
                        }
                    }
                    val first = career.firstOrNull { it.history.size >= 2 }
                    if (first != null) {
                        Spacer(Modifier.height(4.dp))
                        Text("Recent performance · ${first.name}", color = pal.muted, fontSize = 11.sp)
                        val pts = first.history.takeLast(10).map { it.average.toFloat() }
                        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
                            val minV = (pts.minOrNull() ?: 0f) * 0.9f
                            val maxV = ((pts.maxOrNull() ?: 1f) * 1.05f).coerceAtLeast(minV + 1f)
                            val path = Path()
                            pts.forEachIndexed { i, v ->
                                val x = size.width * i / (pts.size - 1).coerceAtLeast(1)
                                val y = size.height * (1f - (v - minV) / (maxV - minV))
                                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            drawPath(path, accent, style = Stroke(width = 2.5f))
                            pts.forEachIndexed { i, v ->
                                val x = size.width * i / (pts.size - 1).coerceAtLeast(1)
                                val y = size.height * (1f - (v - minV) / (maxV - minV))
                                drawCircle(accent, radius = 3f, center = Offset(x, y))
                            }
                        }
                    }
                    if (recentThrows > 0) Text("$recentThrows throws recorded on this phone", color = pal.muted, fontSize = 10.sp)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { refreshTick++ }, modifier = Modifier.weight(1f)) { Text("Refresh") }
            Button(onClick = onOpenScan, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text(if (state.scanning) "Open scanner" else "Start scanner") }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun QuickStartCard(app: DartLensApp, onStarted: (String) -> Unit) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    var mode by remember { mutableStateOf(GameMode.X01_501) }
    var players by remember { mutableStateOf("Player 1, Player 2") }
    var doubleOut by remember { mutableStateOf(true) }
    var doubleIn by remember { mutableStateOf(false) }
    var masterOut by remember { mutableStateOf(false) }
    var startScore by remember { mutableStateOf("501") }
    var legs by remember { mutableStateOf("1") }
    var sets by remember { mutableStateOf("1") }
    var countUpRounds by remember { mutableStateOf("8") }
    var atcBull by remember { mutableStateOf(true) }
    var drill by remember { mutableStateOf(PracticeDrill.AROUND_THE_CLOCK) }
    var target by remember { mutableStateOf("D20") }
    var practiceRounds by remember { mutableStateOf("5") }
    var bobBull by remember { mutableStateOf(true) }
    var botOn by remember { mutableStateOf(false) }
    var botAvg by remember { mutableStateOf(60) }

    PanelCard {
        CardTitle("Quick Start Match", trailing = { StatusChip("New game", accent) })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GameMode.values().forEach { m ->
                FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(m.displayName, fontSize = 11.sp) })
            }
        }
        Text(mode.description, color = pal.muted, fontSize = 11.sp)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(value = players, onValueChange = { players = it }, label = { Text("Players (comma separated, 1-4)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        if (mode.isX01) {
            if (mode == GameMode.X01_CUSTOM) {
                OutlinedTextField(value = startScore, onValueChange = { startScore = it.filter { c -> c.isDigit() }.take(4) }, label = { Text("Starting score (2-2000)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Double out", color = pal.muted, fontSize = 12.sp)
                Switch(checked = doubleOut, onCheckedChange = { doubleOut = it; if (it) masterOut = false })
                Text("Master out", color = pal.muted, fontSize = 12.sp)
                Switch(checked = masterOut, onCheckedChange = { masterOut = it; if (it) doubleOut = false })
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Double in", color = pal.muted, fontSize = 12.sp)
                Switch(checked = doubleIn, onCheckedChange = { doubleIn = it })
                OutlinedTextField(value = legs, onValueChange = { legs = it.filter { c -> c.isDigit() }.take(1) }, label = { Text("Legs") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = sets, onValueChange = { sets = it.filter { c -> c.isDigit() }.take(1) }, label = { Text("Sets") }, modifier = Modifier.weight(1f), singleLine = true)
            }
        }
        if (mode.isX01) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Play against a bot (DartBot)", color = pal.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = botOn, onCheckedChange = { botOn = it })
            }
            if (botOn) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(40, 50, 60, 70, 80, 90, 100).forEach { a ->
                        FilterChip(selected = botAvg == a, onClick = { botAvg = a }, label = { Text("Bot $a avg", fontSize = 11.sp) })
                    }
                }
            }
        }
        if (mode == GameMode.COUNT_UP) {
            OutlinedTextField(value = countUpRounds, onValueChange = { countUpRounds = it.filter { c -> c.isDigit() }.take(2) }, label = { Text("Rounds (1-50)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        }
        if (mode == GameMode.AROUND_THE_CLOCK) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Bull last (target 25)", color = pal.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = atcBull, onCheckedChange = { atcBull = it })
            }
        }
        if (mode == GameMode.PRACTICE) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PracticeDrill.values().forEach { d -> FilterChip(selected = drill == d, onClick = { drill = d }, label = { Text(d.title, fontSize = 11.sp) }) }
            }
            Text(drill.description, color = pal.muted, fontSize = 11.sp)
            if (drill == PracticeDrill.DOUBLES || drill == PracticeDrill.TRIPLES) {
                OutlinedTextField(value = target, onValueChange = { target = it.uppercase().take(4) }, label = { Text(if (drill == PracticeDrill.DOUBLES) "Target double (e.g. D20)" else "Target triple (e.g. T20)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
            OutlinedTextField(value = practiceRounds, onValueChange = { practiceRounds = it.filter { c -> c.isDigit() }.take(2) }, label = { Text("Visits / cycles (1-50)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        }
        if (mode == GameMode.CHECKOUT_PRACTICE) {
            OutlinedTextField(value = practiceRounds, onValueChange = { practiceRounds = it.filter { c -> c.isDigit() }.take(2) }, label = { Text("Checkout attempts (1-50)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        }
        if (mode == GameMode.BOBS_27) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Include bull round", color = pal.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = bobBull, onCheckedChange = { bobBull = it })
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                val baseNames = players.split(",").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("Player 1") }.take(4)
                val withBot = mode.isX01 && botOn && baseNames.size < 4
                val names = if (withBot) baseNames + "DartBot $botAvg" else baseNames
                val msg = try {
                    val cfg = GameConfig(
                        mode = mode, playerNames = names, doubleOut = if (mode.isX01) doubleOut else true,
                        countUpRounds = countUpRounds.toIntOrNull()?.coerceIn(1, 50) ?: 8, atcIncludeBull = atcBull,
                        startScore = if (mode == GameMode.X01_CUSTOM) startScore.toIntOrNull() ?: 0 else 0,
                        doubleIn = mode.isX01 && doubleIn, masterOut = mode.isX01 && masterOut,
                        legsToWin = legs.toIntOrNull()?.coerceIn(1, 9) ?: 1, setsToWin = sets.toIntOrNull()?.coerceIn(1, 9) ?: 1,
                        practiceDrill = drill, practiceTarget = target, practiceRounds = practiceRounds.toIntOrNull()?.coerceIn(1, 50) ?: 5,
                        practiceSeed = (System.currentTimeMillis() % 100000).toInt(), bobIncludesBull = bobBull,
                        botPlayer = if (withBot) names.lastIndex else -1, botAverage = if (withBot) botAvg.toDouble() else 0.0
                    )
                    app.coordinator.newGame(cfg)
                } catch (e: Exception) {
                    "Cannot start the game: ${e.message}"
                }
                onStarted(msg)
            },
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)
        ) { Text("Quick Start") }
    }
}
