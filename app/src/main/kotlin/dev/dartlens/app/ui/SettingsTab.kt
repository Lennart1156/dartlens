package dev.dartlens.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.data.Backup
import dev.dartlens.app.scan.ScanUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun SettingsTab(
    app: DartLensApp, state: ScanUiState, serverRunning: Boolean, port: Int,
    onOpenDiagnostics: () -> Unit, onOpenNetwork: () -> Unit, onOpenHistory: () -> Unit
) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var restoreText by remember { mutableStateOf("") }
    var widthText by remember { mutableStateOf(app.settings.processingWidth.toString()) }
    var sensitivity by remember { mutableStateOf(app.settings.scannerSensitivity) }
    var acceptConf by remember { mutableStateOf(app.settings.acceptConfidence) }
    var boundary by remember { mutableStateOf(app.settings.boundaryGuardMm) }
    var shiftThr by remember { mutableStateOf(app.settings.cameraShiftThreshold) }
    fun refresh() { tick++ }

    val s = app.settings
    val createBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val text = Backup.export(app)
                        context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        text.length
                    }.getOrNull()
                }
                message = if (res != null) "Backup saved ($res characters: settings, calibrations, matches, throws)." else "Backup could not be saved."
            }
        }
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    val text = runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
                    if (text == null) "Backup file could not be read." else Backup.restore(app, text)
                }
                message = res
                app.themeFlow.value = s.theme; app.accentFlow.value = s.accent; app.densityFlow.value = s.density
                refresh()
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenTitle("Settings", "Appearance, scanner, network and data")
        message?.let { Text(it, color = accent, fontSize = 12.sp) }

        // ------------------------------------------------ appearance
        PanelCard {
            CardTitle("Appearance")
            Text("Theme", color = pal.muted, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("dark" to "Dark", "light" to "Light", "system" to "System").forEach { (k, l) ->
                    FilterChip(selected = s.theme == k, onClick = { s.theme = k; app.themeFlow.value = k; refresh() }, label = { Text(l, fontSize = 12.sp) })
                }
            }
            Text("Accent colour", color = pal.muted, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                ACCENT_CHOICES.forEach { (key, label) ->
                    val c = accentColor(key)
                    Box(
                        Modifier.size(30.dp).background(c, CircleShape)
                            .then(if (s.accent == key) Modifier.padding(0.dp).border(2.dp, pal.text, CircleShape) else Modifier)
                            .clickableNoRipple { s.accent = key; app.accentFlow.value = key; refresh() },
                        contentAlignment = Alignment.Center
                    ) {
                        if (s.accent == key) Text("✓", color = androidx.compose.ui.graphics.Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            Text("Selected: ${ACCENT_CHOICES.firstOrNull { it.first == s.accent }?.second ?: "Red"}", color = pal.muted, fontSize = 10.sp)
            Text("Interface density", color = pal.muted, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = s.density != "compact", onClick = { s.density = "comfortable"; app.densityFlow.value = "comfortable"; refresh() }, label = { Text("Comfortable", fontSize = 12.sp) })
                FilterChip(selected = s.density == "compact", onClick = { s.density = "compact"; app.densityFlow.value = "compact"; refresh() }, label = { Text("Compact", fontSize = 12.sp) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Animations and visual highlights", color = pal.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = s.animationsEnabled, onCheckedChange = { s.animationsEnabled = it; refresh() })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sound effects (detected, confirmed, bust, checkout, leg, match)", color = pal.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = s.soundEnabled, onCheckedChange = { s.soundEnabled = it; refresh() })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Voice caller (scores, busts, checkouts, game shots)", color = pal.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = s.voiceCaller, onCheckedChange = { s.voiceCaller = it; if (it) app.voice.speak("Voice caller on"); refresh() })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Keep the screen on", color = pal.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = s.keepScreenOn, onCheckedChange = { s.keepScreenOn = it; refresh() })
            }
            Text("Favourite checkout double (used first in checkout hints)", color = pal.muted, fontSize = 11.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "None", 20 to "D20", 16 to "D16", 18 to "D18", 12 to "D12", 10 to "D10", 8 to "D8", 4 to "D4", 2 to "D2", 1 to "D1", 25 to "Bull").forEach { (v, l) ->
                    FilterChip(selected = s.favouriteDouble == v, onClick = { s.favouriteDouble = v; refresh() }, label = { Text(l, fontSize = 12.sp) })
                }
            }
        }

        // ------------------------------------------------ scanner
        PanelCard {
            CardTitle("Camera and scanner")
            Text("Camera lens", color = pal.muted, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = s.cameraLens != "front", onClick = { s.cameraLens = "back"; refresh(); message = "Camera lens: back (restart the camera)" }, label = { Text("Back", fontSize = 12.sp) })
                FilterChip(selected = s.cameraLens == "front", onClick = { s.cameraLens = "front"; refresh(); message = "Camera lens: front (restart the camera)" }, label = { Text("Front", fontSize = 12.sp) })
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = widthText, onValueChange = { widthText = it.filter { c -> c.isDigit() }.take(4) }, label = { Text("Processing width (480-960)") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Camera guide ring (auto-fits the detected board)", color = pal.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = s.showGuide, onCheckedChange = { s.showGuide = it; refresh() })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Automatic board detect and calibration (no centring needed)", color = pal.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = s.autoDetect, onCheckedChange = { s.autoDetect = it; app.coordinator.applyScannerSettings(); refresh() })
            }
            Text("Scanner sensitivity: ${"%.2f".format(java.util.Locale.US, sensitivity.toDouble())} (higher finds fainter darts, more noise risk)", color = pal.muted, fontSize = 11.sp)
            Slider(value = sensitivity, onValueChange = { sensitivity = (Math.round(it * 20f) / 20f) }, valueRange = 0.6f..1.4f)
            Text("Detection confidence threshold: ${(acceptConf * 100).roundToInt()} % (below this a dart waits for review)", color = pal.muted, fontSize = 11.sp)
            Slider(value = acceptConf, onValueChange = { acceptConf = (Math.round(it * 100f) / 100f) }, valueRange = 0.55f..0.95f)
            Text("Segment boundary guard: ${"%.1f".format(java.util.Locale.US, boundary.toDouble())} mm", color = pal.muted, fontSize = 11.sp)
            Slider(value = boundary, onValueChange = { boundary = (Math.round(it * 10f) / 10f) }, valueRange = 1f..6f)
            Text("Camera movement warning threshold: correlation ${"%.2f".format(java.util.Locale.US, shiftThr.toDouble())}", color = pal.muted, fontSize = 11.sp)
            Slider(value = shiftThr, onValueChange = { shiftThr = (Math.round(it * 100f) / 100f) }, valueRange = 0.85f..0.98f)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    s.processingWidth = (widthText.toIntOrNull() ?: 640).coerceIn(480, 960)
                    widthText = s.processingWidth.toString()
                    s.scannerSensitivity = sensitivity; s.acceptConfidence = acceptConf
                    s.boundaryGuardMm = boundary; s.cameraShiftThreshold = shiftThr
                    app.coordinator.applyScannerSettings()
                    message = "Scanner settings applied."
                    refresh()
                }, shape = RoundedCornerShape(10.dp)) { Text("Apply scanner settings") }
                OutlinedButton(onClick = {
                    widthText = "640"; sensitivity = 1.0f; acceptConf = 0.70f; boundary = 2.5f; shiftThr = 0.92f
                    s.processingWidth = 640; s.scannerSensitivity = 1.0f; s.acceptConfidence = 0.70f; s.boundaryGuardMm = 2.5f; s.cameraShiftThreshold = 0.92f
                    app.coordinator.applyScannerSettings(); message = "Scanner settings reset to defaults."; refresh()
                }) { Text("Defaults") }
            }
            Text("Adaptive processing lowers the frame rate automatically when processing is slow or the phone gets hot. It never changes the detection math.", color = pal.muted, fontSize = 10.sp)
        }

        // ------------------------------------------------ network
        PanelCard {
            CardTitle("Network", trailing = { StatusChip(if (serverRunning) "Running :$port" else "Off", if (serverRunning) accent else pal.muted) })
            Text("Host: ${s.hostName} · guest permission: ${s.guestPermission} · admin PIN: ${if (s.adminPin != null) "set" else "not set"}", color = pal.muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    message = if (serverRunning) app.server.stop() else { s.serverPort = s.serverPort.coerceIn(1024, 65535); app.server.start(s.serverPort) }
                    refresh()
                }, shape = RoundedCornerShape(10.dp)) { Text(if (serverRunning) "Stop server" else "Start server") }
                OutlinedButton(onClick = onOpenNetwork) { Text("Network and QR") }
            }
        }

        // ------------------------------------------------ privacy & data
        PanelCard {
            CardTitle("Privacy and data")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Store corrections and accepted darts in the local evaluation log", color = pal.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = s.storeEvaluations, onCheckedChange = { s.storeEvaluations = it; refresh() })
            }
            Text("All matches, throws, calibrations and settings stay on this phone. The LAN server only shares them with devices you allow on your Wi-Fi. The admin PIN is never exported.", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { createBackup.launch("dartlens-backup.json") }, shape = RoundedCornerShape(10.dp)) { Text("Export backup") }
                OutlinedButton(onClick = { openBackup.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text("Restore from file") }
            }
            Text("Restore from pasted JSON", color = pal.muted, fontSize = 11.sp)
            OutlinedTextField(value = restoreText, onValueChange = { restoreText = it }, label = { Text("Paste backup JSON here") }, modifier = Modifier.fillMaxWidth().height(96.dp), maxLines = 4)
            OutlinedButton(onClick = {
                if (restoreText.isBlank()) message = "Paste a backup first."
                else {
                    message = Backup.restore(app, restoreText)
                    app.themeFlow.value = s.theme; app.accentFlow.value = s.accent; app.densityFlow.value = s.density
                    refresh()
                }
            }) { Text("Restore pasted backup") }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { app.coordinator.resetBackground(); message = "Board background model cleared." }) { Text("Reset board background") }
                OutlinedButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { app.db.evaluations().clearAll() }
                        message = "Local evaluation log cleared."
                    }
                }) { Text("Clear evaluation log") }
            }
        }

        PanelCard {
            CardTitle("Tools")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenDiagnostics, modifier = Modifier.weight(1f)) { Text("Diagnostics", fontSize = 12.sp) }
                OutlinedButton(onClick = onOpenHistory, modifier = Modifier.weight(1f)) { Text("Match history", fontSize = 12.sp) }
            }
            Spacer(Modifier.height(6.dp))
            InfoRow("App version", "3.1.0")
            InfoRow("Calibration", if (state.calibrated) "${state.calibrationName} (${(state.calibrationQuality * 100).roundToInt()} %)" else "Not calibrated")
            InfoRow("Lens distortion model", "Brown radial (k1, k2), manual")
            Text("Tip position decides the score. Low confidence darts always wait for manual confirmation.", color = pal.muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(16.dp))
    }
}

private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)
