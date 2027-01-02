package dev.dartlens.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.data.CalibrationEntity
import dev.dartlens.app.scan.DartView
import dev.dartlens.app.scan.GameView
import dev.dartlens.app.scan.ScanUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ScanTab(app: DartLensApp, state: ScanUiState, game: GameView?, onOpenGame: () -> Unit, onStartScan: () -> Unit, onStopScan: () -> Unit) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    var message by remember { mutableStateOf<String?>(null) }
    var manualMode by remember { mutableStateOf(false) }
    val manualPoints = remember { mutableStateListOf<Pair<Double, Double>>() }
    var showGuide by remember { mutableStateOf(app.settings.showGuide) }
    var profiles by remember { mutableStateOf(emptyList<CalibrationEntity>()) }
    var k1Slider by remember { mutableStateOf(state.distortionK1.toFloat()) }
    var k2Slider by remember { mutableStateOf(state.distortionK2.toFloat()) }
    var correcting by remember { mutableStateOf<DartView?>(null) }
    var refreshKey by remember { mutableStateOf(0) }

    LaunchedEffect(state.distortionK1, state.distortionK2, state.calibrationName, state.calibrated, refreshKey) {
        k1Slider = state.distortionK1.toFloat(); k2Slider = state.distortionK2.toFloat()
        profiles = app.coordinator.calibrationList()
    }
    val fw = if (state.frameWidth > 0) state.frameWidth else 960
    val fh = if (state.frameHeight > 0) state.frameHeight else 540
    val scanning = state.scanning

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenTitle("Scan", "Camera, calibration and live darts")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = if (scanning) onStopScan else onStartScan, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                Text(if (scanning) "Stop camera" else "Start camera")
            }
            OutlinedButton(onClick = { app.coordinator.resetBackground(); message = "Background model reset. Keep the board clear." }, modifier = Modifier.weight(1f)) {
                Text("Reset background")
            }
        }
        CameraPreview(
            app, state, Modifier.fillMaxWidth().aspectRatio(16f / 9f), showGuide = showGuide,
            manualMode = manualMode, manualPoints = manualPoints.toList(),
            onTap = { nx, ny ->
                if (manualMode) {
                    manualPoints.add(nx to ny)
                    if (manualPoints.size == 5) {
                        val name = "Manual " + SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date())
                        message = app.coordinator.manualCalibrate(manualPoints.toList(), fw, fh, name, k1Slider.toDouble(), k2Slider.toDouble())
                        manualMode = false
                        manualPoints.clear()
                    }
                }
            }
        )
        PanelCard {
            val cand = state.calCandidate
            if (cand != null) {
                CardTitle(if (state.autoDetect && !state.calibrated) "Board found automatically" else "Detected board", trailing = { StatusChip(if (cand.acceptable) "Ready" else "Low confidence", if (cand.acceptable) accent else pal.warn) })
                InfoRow("Quality", "${(cand.quality * 100).roundToInt()} %")
                Text(
                    if (!cand.acceptable) cand.reason
                    else if (state.autoDetect && !state.calibrated) "The ring fits the board. Confirm now to use it at once, or wait: one more matching frame applies it automatically."
                    else "Check the outline on the preview, then confirm the board.",
                    color = if (cand.acceptable) pal.text else pal.warn, fontSize = 12.sp
                )
                if (cand.notes.isNotEmpty()) Text(cand.notes.joinToString(" · "), color = pal.muted, fontSize = 11.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (cand.acceptable) Button(onClick = { message = app.coordinator.confirmAutoCalibration() }) { Text("Confirm board") }
                    OutlinedButton(onClick = { message = app.coordinator.discardAutoCalibration() }) { Text("Discard") }
                }
            }
            if (state.calibrated) {
                CardTitle(
                    "Calibration", trailing = {
                        StatusChip("${(state.calibrationQuality * 100).roundToInt()} %", if (state.calibrationQuality >= 0.55) accent else pal.warn)
                    }
                )
                Text(state.calibrationName, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = pal.text)
                if (state.cameraMoved) {
                    Text("Camera moved (match ${(state.cameraCorrelation * 100).roundToInt()} %). Put the phone back or run calibration again.", color = pal.warn, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                InfoRow("Distortion", "k1 ${"%.2f".format(Locale.US, state.distortionK1)} · k2 ${"%.2f".format(Locale.US, state.distortionK2)}")
                if (state.calibrationReport.isNotEmpty()) Text(state.calibrationReport, color = pal.muted, fontSize = 11.sp)
                if (cand == null) {
                    Text("Lens distortion adjustment", color = pal.muted, fontSize = 11.sp)
                    Text("k1 = ${"%.2f".format(Locale.US, k1Slider.toDouble())}", fontSize = 12.sp, color = pal.text)
                    Slider(value = k1Slider, onValueChange = { k1Slider = (Math.round(it * 100f) / 100f) }, valueRange = -0.6f..0.6f)
                    Text("k2 = ${"%.2f".format(Locale.US, k2Slider.toDouble())}", fontSize = 12.sp, color = pal.text)
                    Slider(value = k2Slider, onValueChange = { k2Slider = (Math.round(it * 100f) / 100f) }, valueRange = -0.4f..0.4f)
                    Text("Watch the board outline on the preview: a straight board edge means the distortion fits.", color = pal.muted, fontSize = 11.sp)
                    OutlinedButton(onClick = { message = app.coordinator.setCalibrationDistortion(k1Slider.toDouble(), k2Slider.toDouble()); refreshKey++ }) { Text("Apply lens distortion") }
                }
            } else {
                CardTitle("Calibration", trailing = { StatusChip(if (state.autoDetecting) "Searching" else "None", pal.warn) })
                Text("Point the camera at the board. Auto-detect finds and fits it anywhere in the view, or run Auto-calibrate / place the five markers by hand.", color = pal.muted, fontSize = 12.sp)
                SetupStep(1, "Start the camera", scanning, !scanning)
                SetupStep(2, "Board found (ring auto-fits, no centring)", scanning && state.guideOk, scanning && !state.guideOk)
                SetupStep(3, "Auto-detect fits and calibrates, or place 5 points", state.calCandidate != null || state.calibrated, scanning && state.guideOk && state.calCandidate == null)
                SetupStep(4, "Confirm the board", state.calibrated, state.calCandidate?.acceptable == true)
            }
            if (cand != null && !cand.acceptable) {
                Text("K1 ${"%.2f".format(Locale.US, k1Slider.toDouble())} · K2 ${"%.2f".format(Locale.US, k2Slider.toDouble())}", color = pal.muted, fontSize = 11.sp)
                Slider(value = k1Slider, onValueChange = { k1Slider = (Math.round(it * 100f) / 100f) }, valueRange = -0.6f..0.6f)
                OutlinedButton(onClick = { app.coordinator.setCalibrationDistortion(k1Slider.toDouble(), k2Slider.toDouble()); message = "Distortion applied to detected board" }) { Text("Apply lens distortion to detected board") }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { message = app.coordinator.autoCalibrate(); refreshKey++ }, enabled = scanning, modifier = Modifier.weight(1f)) {
                    Text(if (state.calCandidate != null) "Scan again" else "Auto-calibrate")
                }
                OutlinedButton(onClick = {
                    manualMode = !manualMode; manualPoints.clear()
                    message = if (manualMode) "Tap five points: bull, D20 top, D6 right, D3 bottom, D11 left" else null
                }, modifier = Modifier.weight(1f)) { Text(if (manualMode) "Cancel manual" else "Manual (5 points)") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Camera guide ring (auto-fit)", color = pal.muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                FilterChip(selected = showGuide, onClick = { showGuide = !showGuide; app.settings.showGuide = showGuide }, label = { Text(if (showGuide) "On" else "Off", fontSize = 11.sp) })
            }
        }
        message?.let { Text(it, color = accent, fontSize = 12.sp) }
        if (state.cameraMoved && state.calibrated) {
            PanelCard {
                Text("Recalibration recommended", fontWeight = FontWeight.SemiBold, color = pal.warn, fontSize = 13.sp)
                Text("The camera view changed while scanning. Detections are paused until the view returns, or run Auto-calibrate again.", color = pal.muted, fontSize = 12.sp)
                OutlinedButton(onClick = { message = app.coordinator.autoCalibrate() }, enabled = scanning) { Text("Re-run Auto-calibrate") }
            }
        }
        if (state.pending.isNotEmpty()) {
            PanelCard {
                CardTitle("Needs review (${state.pending.size})", trailing = { StatusChip("Low confidence", pal.warn) })
                Text("These darts are not scored yet. Accept, reject or correct the score.", color = pal.muted, fontSize = 11.sp)
                state.pending.forEach { d ->
                    DartSummaryRow(d) {
                        Row {
                            Button(onClick = { message = app.coordinator.acceptPending(d.id) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("Accept", fontSize = 11.sp) }
                            Spacer(Modifier.padding(horizontal = 2.dp))
                            OutlinedButton(onClick = { message = app.coordinator.rejectPending(d.id) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("Reject", fontSize = 11.sp) }
                            OutlinedButton(onClick = { correcting = d }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("Edit", fontSize = 11.sp) }
                        }
                    }
                }
            }
        }
        PanelCard {
            CardTitle("Darts on the board (${state.activeDarts.size})")
            if (state.activeDarts.isEmpty()) Text("No darts detected yet.", color = pal.muted, fontSize = 12.sp)
            state.activeDarts.forEach { d -> DartSummaryRow(d, trailing = { if (d.autoAccepted) StatusChip("Scored", accent) else StatusChip("Review", pal.warn) }) }
        }
        PanelCard {
            CardTitle("Game", trailing = { TextButton(onClick = onOpenGame) { Text("Open", fontSize = 12.sp) } })
            if (game == null) Text("No active game. Use Quick Start on the Home tab.", color = pal.muted, fontSize = 12.sp)
            else {
                Text("${game.config.mode.displayName} · turn ${game.state.turnNumber} · ${game.state.current.name}", color = pal.muted, fontSize = 12.sp)
                Text(scoreLine(game.state), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = pal.text)
            }
            if (state.lastEvent.isNotEmpty()) Text(state.lastEvent, color = pal.muted, fontSize = 11.sp)
            state.warnings.forEach { Text(it, color = pal.muted, fontSize = 11.sp) }
            if (!scanning && state.lastProcessMs > 0) Text("Processing ${fmtMs(state.lastProcessMs)} ms · ${fmtMs(state.processingFps)} fps", color = pal.muted, fontSize = 11.sp)
        }
        PanelCard {
            CardTitle("Calibration profiles (${profiles.size})")
            if (profiles.isEmpty()) Text("No saved calibration profiles.", color = pal.muted, fontSize = 12.sp)
            profiles.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontSize = 12.sp, color = pal.text, fontWeight = FontWeight.SemiBold)
                        Text("quality ${(p.quality * 100).roundToInt()}% · k1 ${"%.2f".format(Locale.US, p.distortionK1)} · ${SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(p.createdAtMs))}" + (if (p.active) " · active" else ""), color = pal.muted, fontSize = 10.sp)
                    }
                    if (!p.active) TextButton(onClick = { message = app.coordinator.activateCalibration(p.id) ?: "Activated"; refreshKey++ }) { Text("Use", fontSize = 12.sp) }
                    TextButton(onClick = { app.coordinator.deleteCalibration(p.id); refreshKey++; message = "Profile deleted" }) { Text("Delete", fontSize = 12.sp, color = pal.bad) }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    correcting?.let { d ->
        SegmentPickerDialog(title = "Correct dart (was ${d.label})", onDismiss = { correcting = null }) { label ->
            message = app.coordinator.acceptPending(d.id, label)
            correcting = null
        }
    }
}

private fun fmtMs(v: Double): String = "%.1f".format(Locale.US, v)
