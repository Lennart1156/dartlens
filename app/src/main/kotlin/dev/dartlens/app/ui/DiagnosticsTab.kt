package dev.dartlens.app.ui

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.scan.ScanUiState
import dev.dartlens.app.server.LanAddress
import dev.dartlens.core.scanner.SelfTestReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private fun fmt(v: Double, digits: Int = 1): String = "%.${digits}f".format(Locale.US, v)

@Composable
fun DiagnosticsScreen(app: DartLensApp, state: ScanUiState, onBack: () -> Unit) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var chart by remember { mutableStateOf("fps") }
    var testing by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<SelfTestReport?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            ScreenTitle("Scanner Diagnostics", "Live performance and self-test")
        }
        message?.let { Text(it, color = accent, fontSize = 12.sp) }
        PanelCard {
            CardTitle("Live metrics", trailing = { if (state.scanning) StatusChip("Scanning", accent) else StatusChip("Camera off", pal.muted) })
            InfoRow("Camera FPS", fmt(state.cameraFps))
            InfoRow("Processing FPS", fmt(state.processingFps))
            InfoRow("Detection latency", fmt(state.lastProcessMs) + " ms")
            InfoRow("Image resolution", if (state.frameWidth > 0) "${state.frameWidth} x ${state.frameHeight}" else "—")
            InfoRow("CPU usage", fmt(state.cpuPercent) + " %")
            InfoRow("Memory usage", fmt(state.memoryMb) + " MB")
            val thermalColor = if (state.thermal in setOf("severe", "critical", "emergency", "shutdown")) pal.bad else if (state.thermal == "moderate") pal.warn else pal.text
            InfoRow("Thermal status", state.thermal, thermalColor)
            InfoRow("Last detection confidence", if (state.lastConfidence > 0) "${(state.lastConfidence * 100).roundToInt()} %" else "—")
            InfoRow("Calibration", if (state.calibrated) "${state.calibrationName} · ${(state.calibrationQuality * 100).roundToInt()} %" + (if (state.cameraMoved) " · CAMERA MOVED" else "") else "Not calibrated", if (state.calibrated && !state.cameraMoved) pal.text else pal.warn)
            InfoRow("Dropped / skipped frames", "${state.skippedFrames} skipped (adaptive processing)")
            InfoRow("Adaptive frame stride", if (state.skippedFrames > 0 || state.processingFps < state.cameraFps * 0.8) "Active at low FPS" else "Normal")
        }
        PanelCard {
            CardTitle("Performance graph")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("fps" to "FPS", "latency" to "Latency", "cpu" to "CPU", "memory" to "Memory").forEach { (k, l) ->
                    FilterChip(selected = chart == k, onClick = { chart = k }, label = { Text(l, fontSize = 11.sp) })
                }
            }
            val series: List<Double> = when (chart) {
                "latency" -> state.latencyHistory
                "cpu" -> state.cpuHistory
                "memory" -> state.memoryHistory
                else -> state.fpsHistory
            }
            if (series.size < 2) Text("Collecting samples while the camera runs…", color = pal.muted, fontSize = 12.sp)
            else {
                val minV = series.minOrNull() ?: 0.0
                val maxV = series.maxOrNull() ?: 1.0
                val avg = series.average()
                InfoRow("Samples", "${series.size} · min ${fmt(minV)} · avg ${fmt(avg)} · max ${fmt(maxV)}" + (if (chart == "fps") "" else if (chart == "latency") " ms" else if (chart == "cpu") " %" else " MB"))
                val lo = if (chart == "fps") 0.0 else minV * 0.9
                val span = ((maxV - lo).coerceAtLeast(0.001))
                Canvas(Modifier.fillMaxWidth().height(110.dp)) {
                    for (g in 0..3) {
                        val y = size.height * g / 3f
                        drawLine(pal.line, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                    }
                    val path = Path()
                    series.forEachIndexed { i, v ->
                        val x = size.width * i / (series.size - 1)
                        val y = size.height * (1f - ((v - lo) / span).toFloat().coerceIn(0f, 1f))
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, accent, style = Stroke(width = 2.5f))
                }
            }
        }
        PanelCard {
            CardTitle("Scanner self-test", trailing = { if (report != null) StatusChip(if (report!!.passed) "Passed" else "Failed", if (report!!.passed) pal.good else pal.bad) })
            Text("Runs the real detection pipeline on synthetic frames rendered on the phone. No camera, network or stored data needed.", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.height(6.dp))
            Button(onClick = {
                if (!testing) {
                    testing = true; message = null
                    scope.launch {
                        val r = withContext(Dispatchers.Default) { runCatching { app.coordinator.selfTestReport() }.getOrNull() }
                        report = r
                        testing = false
                        message = if (r == null) "Self-test could not run." else "Self-test ${r.passedCount}/${r.items.size} checks passed in ${fmt(r.totalMs, 0)} ms."
                    }
                }
            }, enabled = !testing, shape = RoundedCornerShape(10.dp)) { Text(if (testing) "Running self-test…" else "Run scanner self-test") }
            report?.let { r ->
                Spacer(Modifier.height(6.dp))
                r.items.forEach { item ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (item.passed) "✓" else "✗", color = if (item.passed) pal.good else pal.bad, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Spacer(Modifier.padding(horizontal = 3.dp))
                            Text(item.name, color = pal.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text("${fmt(item.durationMs, 0)} ms", color = pal.muted, fontSize = 10.sp)
                        }
                        Text(item.detail, color = pal.muted, fontSize = 11.sp)
                    }
                }
            }
        }
        PanelCard {
            CardTitle("Diagnostic log", trailing = { StatusChip("${app.coordinator.diagnosticLog().lines().size} lines", pal.muted) })
            Text("Share the log (events, scanner timings, network, errors) with your notes.", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val text = buildString {
                        appendLine("DartLens 3.0.0 diagnostic log")
                        appendLine("Time: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
                        appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE})")
                        appendLine("Calibrated: ${state.calibrated} (${state.calibrationName}, quality ${fmt(state.calibrationQuality, 2)}, k1 ${fmt(state.distortionK1, 3)}, k2 ${fmt(state.distortionK2, 3)})")
                        appendLine("Camera: ${state.scanning} ${state.frameWidth}x${state.frameHeight} fps ${fmt(state.cameraFps)} procFps ${fmt(state.processingFps)} latency ${fmt(state.lastProcessMs)} ms skipped ${state.skippedFrames}")
                        appendLine("CPU ${fmt(state.cpuPercent)} % · Memory ${fmt(state.memoryMb)} MB · Thermal ${state.thermal}")
                        appendLine("")
                        append(app.coordinator.diagnosticLog())
                    }
                    try {
                        val dir = File(context.cacheDir, "logs").apply { mkdirs() }
                        val file = File(dir, "dartlens-diagnostics-${System.currentTimeMillis()}.txt")
                        file.writeText(text)
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, "DartLens diagnostics")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "Export diagnostics log"))
                        message = "Log exported: ${file.name}"
                    } catch (e: Exception) {
                        message = "Could not share the log: ${e.message}"
                    }
                }) { Text("Export / share log") }
                OutlinedButton(onClick = {
                    val dir = File(context.filesDir, "logs").apply { mkdirs() }
                    val file = File(dir, "dartlens-diagnostics-${System.currentTimeMillis()}.txt")
                    runCatching { file.writeText(app.coordinator.diagnosticLog()) }
                    message = if (file.exists()) "Log saved to ${file.absolutePath}" else "Could not save the log"
                }) { Text("Save to app folder") }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun NetworkScreen(app: DartLensApp, state: ScanUiState, serverRunning: Boolean, port: Int, onBack: () -> Unit) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    var message by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    var hostName by remember { mutableStateOf(app.settings.hostName) }
    var portText by remember { mutableStateOf(app.settings.serverPort.toString()) }
    var pinText by remember { mutableStateOf("") }
    var showPin by remember { mutableStateOf(false) }
    LaunchedEffect(tick, state.scanning) { /* refresh device list */ }
    val urls = remember(serverRunning, port, tick) { LanAddress.candidates().map { "http://$it:$port" } }
    val joinUrl = remember(urls) { urls.firstOrNull()?.let { "$it/?join=1" } ?: "" }
    val devices = app.server.activeClients()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            ScreenTitle("Network", "LAN host, QR join and devices")
        }
        message?.let { Text(it, color = accent, fontSize = 12.sp) }
        PanelCard {
            CardTitle("LAN server", trailing = { StatusChip(if (serverRunning) "Running :$port" else "Stopped", if (serverRunning) accent else pal.muted) })
            Text("The phone is the host. Other devices use the web dashboard in a browser on the same Wi-Fi. No app install needed.", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = portText, onValueChange = { portText = it.filter { c -> c.isDigit() }.take(5) }, label = { Text("Port") }, modifier = Modifier.weight(1f), singleLine = true, enabled = !serverRunning)
                Button(onClick = {
                    if (serverRunning) { message = app.server.stop() }
                    else {
                        val p = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: 8080
                        app.settings.serverPort = p
                        message = app.server.start(p)
                    }
                    tick++
                }, shape = RoundedCornerShape(10.dp)) { Text(if (serverRunning) "Stop server" else "Start server") }
            }
            if (serverRunning) {
                Spacer(Modifier.height(4.dp))
                if (urls.isEmpty()) Text("No Wi-Fi / LAN address found. Connect the phone to Wi-Fi.", color = pal.warn, fontSize = 12.sp)
                urls.forEach { u -> Text(u, color = accent, fontWeight = FontWeight.Bold, fontSize = 15.sp) }
                Text("Guest permission: ${app.settings.guestPermission} · Admin PIN: ${if (app.settings.adminPin != null) "set" else "not set"}", color = pal.muted, fontSize = 11.sp)
            }
        }
        if (serverRunning && joinUrl.isNotEmpty()) {
            PanelCard {
                CardTitle("QR join")
                Text("Scan with a phone camera to open the dashboard and join the game.", color = pal.muted, fontSize = 11.sp)
                val bmp = remember(joinUrl) { qrBitmap(joinUrl, 520) }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                    if (bmp != null) Image(bmp.asImageBitmap(), contentDescription = "Join QR code", modifier = Modifier.size(220.dp))
                    else Text(joinUrl, color = pal.text, fontSize = 12.sp)
                }
                Text(joinUrl, color = pal.muted, fontSize = 10.sp)
            }
        }
        PanelCard {
            CardTitle("Connected devices (${devices.size})", trailing = { TextButton(onClick = { tick++ }) { Text("Refresh", fontSize = 12.sp) } })
            if (devices.isEmpty()) Text(if (serverRunning) "No browser is connected yet." else "Start the LAN server, then open the shown URL.", color = pal.muted, fontSize = 12.sp)
            devices.forEach { d ->
                val id = d["id"] as? String ?: ""
                val perm = d["permission"] as? String ?: "control"
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text((d["name"] as? String ?: "Device") + if (d["admin"] == true) " · admin" else "", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = pal.text)
                            Text("${d["address"]} · permission: $perm", color = pal.muted, fontSize = 11.sp)
                        }
                        StatusChip(perm, if (perm == "control") accent else pal.muted)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            message = app.server.hostSetPermission(id, if (perm == "control") "view" else "control"); tick++
                        }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                            Text(if (perm == "control") "Make view-only" else "Allow control", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { message = app.server.hostKick(id); tick++ }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp)) { Text("Disconnect", fontSize = 11.sp) }
                    }
                }
            }
        }
        PanelCard {
            CardTitle("Host controls")
            OutlinedTextField(value = hostName, onValueChange = { hostName = it.take(32) }, label = { Text("Host name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(4.dp))
            OutlinedButton(onClick = {
                if (hostName.isNotBlank()) { app.settings.hostName = hostName.trim(); message = "Host name saved" } else message = "Enter a host name"
            }) { Text("Save host name") }
            Text("Guests without admin sign-in get:", color = pal.muted, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = app.settings.guestPermission == "control", onClick = { app.settings.guestPermission = "control"; tick++; message = "Guests can control the game" }, label = { Text("Control", fontSize = 11.sp) })
                FilterChip(selected = app.settings.guestPermission == "view", onClick = { app.settings.guestPermission = "view"; tick++; message = "Guests can only view" }, label = { Text("View only", fontSize = 11.sp) })
            }
            Text("Admin PIN (protects host actions in the browser; never exported in backups)", color = pal.muted, fontSize = 11.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = pinText, onValueChange = { pinText = it.filter { c -> c.isDigit() }.take(8) }, label = { Text(if (app.settings.adminPin != null) "New PIN (4-8 digits)" else "Set PIN (4-8 digits)") }, modifier = Modifier.weight(1f), singleLine = true, visualTransformation = if (showPin) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation())
                OutlinedButton(onClick = { showPin = !showPin }) { Text(if (showPin) "Hide" else "Show") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = {
                    if (pinText.length in 4..8) { app.settings.adminPin = pinText; pinText = ""; message = "Admin PIN saved"; tick++ } else message = "PIN must have 4 to 8 digits"
                }, shape = RoundedCornerShape(10.dp)) { Text("Save PIN") }
                OutlinedButton(onClick = { app.settings.adminPin = null; pinText = ""; message = "Admin PIN removed"; tick++ }, enabled = app.settings.adminPin != null) { Text("Remove PIN") }
            }
        }
        PanelCard {
            CardTitle("Connection help")
            Text("If a browser cannot connect:", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = pal.text)
            Text("• Use the same Wi-Fi network as the phone.\n• Disable client isolation on the router (guest Wi-Fi often blocks phone-to-phone traffic).\n• Allow DartLens on the phone firewall and keep the LAN server running.\n• If the connection drops, the dashboard reconnects automatically and shows the connection quality.", color = pal.muted, fontSize = 11.sp)
        }
        Spacer(Modifier.height(16.dp))
    }
}
