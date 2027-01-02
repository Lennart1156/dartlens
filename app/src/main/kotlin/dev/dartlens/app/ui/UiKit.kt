package dev.dartlens.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.scan.DartView
import dev.dartlens.app.scan.GameView
import dev.dartlens.app.scan.ScanUiState
import dev.dartlens.core.game.GameConfig
import dev.dartlens.core.game.GameMode
import dev.dartlens.core.game.GameState
import dev.dartlens.core.game.PlayerGameState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Colours of the active theme. Charcoal dark is the default, light is a true light palette. */
data class Palette(
    val dark: Boolean,
    val bg: Color, val panel: Color, val panel2: Color, val line: Color,
    val text: Color, val muted: Color, val warn: Color, val bad: Color, val good: Color, val info: Color
)

val DarkPalette = Palette(
    dark = true, bg = Color(0xFF111214), panel = Color(0xFF17191C), panel2 = Color(0xFF1F2226), line = Color(0xFF2B2F35),
    text = Color(0xFFF2F3F5), muted = Color(0xFF9AA1AA), warn = Color(0xFFE0A92E), bad = Color(0xFFE5484D),
    good = Color(0xFF3FB950), info = Color(0xFF5B9DF9)
)

val LightPalette = Palette(
    dark = false, bg = Color(0xFFF3F4F6), panel = Color(0xFFFFFFFF), panel2 = Color(0xFFEDEFF2), line = Color(0xFFD9DEE4),
    text = Color(0xFF15171A), muted = Color(0xFF5E6670), warn = Color(0xFFB7791F), bad = Color(0xFFD0353A),
    good = Color(0xFF2E9A45), info = Color(0xFF2F6FD6)
)

/** Accent colour by name. "red" is the default DartLens accent. */
fun accentColor(name: String): Color = when (name) {
    "amber" -> Color(0xFFE0A92E)
    "blue" -> Color(0xFF4C8DF6)
    "teal" -> Color(0xFF1FB89A)
    "violet" -> Color(0xFF9A7CF5)
    "green" -> Color(0xFF3FB950)
    else -> Color(0xFFE5484D)
}

val ACCENT_CHOICES = listOf("red" to "Red", "amber" to "Amber", "blue" to "Blue", "teal" to "Teal", "violet" to "Violet", "green" to "Green")

val LocalAccent = staticCompositionLocalOf { Color(0xFFE5484D) }
val LocalPalette = staticCompositionLocalOf { DarkPalette }

@Composable
fun DartLensTheme(theme: String, accentName: String, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (theme) {
        "light" -> false
        "system" -> systemDark
        else -> true
    }
    val pal = if (dark) DarkPalette else LightPalette
    val accent = accentColor(accentName)
    val scheme = if (dark) darkColorScheme(
        primary = accent, onPrimary = Color.White, secondary = pal.info,
        background = pal.bg, onBackground = pal.text, surface = pal.panel, onSurface = pal.text,
        surfaceVariant = pal.panel2, onSurfaceVariant = pal.muted, error = pal.bad, outline = pal.line
    ) else lightColorScheme(
        primary = accent, onPrimary = Color.White, secondary = pal.info,
        background = pal.bg, onBackground = pal.text, surface = pal.panel, onSurface = pal.text,
        surfaceVariant = pal.panel2, onSurfaceVariant = pal.muted, error = pal.bad, outline = pal.line
    )
    CompositionLocalProvider(LocalAccent provides accent, LocalPalette provides pal) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    val accent = LocalAccent.current
    val pal = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.width(3.dp).height(22.dp).background(accent, RoundedCornerShape(2.dp)))
        Column {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = pal.text)
            if (subtitle != null) Text(subtitle, color = pal.muted, fontSize = 12.sp)
        }
    }
}

@Composable
fun StatusChip(text: String, color: Color) {
    Text(
        text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.background(color.copy(alpha = 0.14f), RoundedCornerShape(999.dp)).padding(horizontal = 9.dp, vertical = 4.dp)
    )
}

@Composable
fun PanelCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val pal = LocalPalette.current
    val base = if (onClick != null) modifier.fillMaxWidth().clickable { onClick() } else modifier.fillMaxWidth()
    Card(
        modifier = base,
        colors = CardDefaults.cardColors(containerColor = pal.panel),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, pal.line)
    ) {
        Column(Modifier.padding(14.dp)) { content() }
    }
}

@Composable
fun CardTitle(text: String, trailing: @Composable (() -> Unit)? = null) {
    val pal = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = pal.text, modifier = Modifier.weight(1f))
        if (trailing != null) trailing()
    }
}

@Composable
fun InfoRow(label: String, value: String, valueColor: Color? = null) {
    val pal = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, color = pal.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(value, color = valueColor ?: pal.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SetupStep(n: Int, text: String, done: Boolean, active: Boolean) {
    val accent = LocalAccent.current
    val pal = LocalPalette.current
    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(18.dp).background(if (done) accent else if (active) pal.warn else pal.panel2, CircleShape), contentAlignment = Alignment.Center) {
            Text(if (done) "✓" else n.toString(), color = if (done) Color.White else if (active) Color(0xFF141414) else pal.muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 12.sp, color = if (done) pal.text else if (active) pal.text else pal.muted, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
    }
}

fun segmentButtonLabels(): List<String> {
    val out = ArrayList<String>()
    for (n in 1..20) { out.add("S$n"); out.add("D$n"); out.add("T$n") }
    out.addAll(listOf("25", "BULL", "MISS"))
    return out
}

@Composable
fun SegmentPickerDialog(title: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 16.sp) },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = {
            Column(Modifier.height(320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (row in segmentButtonLabels().chunked(4)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.forEach { l ->
                            OutlinedButton(
                                onClick = { onPick(l) },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text(l, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    )
}

/** Text shown for one player's main score in the current mode. */
fun playerScoreText(config: GameConfig, p: PlayerGameState): String = when (config.mode) {
    GameMode.CRICKET -> "${p.points} pts"
    GameMode.AROUND_THE_CLOCK -> "${p.atcProgress}/${config.atcTargets.size}"
    GameMode.PRACTICE -> "${p.practiceHits}/${p.practiceAttempts}"
    GameMode.CHECKOUT_PRACTICE -> p.score.toString()
    GameMode.BOBS_27 -> if (p.eliminated) "OUT" else p.score.toString()
    else -> p.score.toString()
}

fun scoreLine(s: GameState): String = s.players.joinToString("   ") { p ->
    if (s.config.mode == GameMode.CRICKET) "${p.name} ${p.points} pts" else "${p.name} ${playerScoreText(s.config, p)}"
} + (s.winner?.let { "  ·  Winner: ${s.players[it].name}" } ?: "")

/** Generates a QR code bitmap with ZXing (bundled, no network). */
fun qrBitmap(text: String, size: Int): Bitmap? = try {
    val hints = mapOf(com.google.zxing.EncodeHintType.MARGIN to 1, com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8")
    val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size, hints)
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    for (y in 0 until size) for (x in 0 until size) bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.WHITE else android.graphics.Color.BLACK)
    bmp
} catch (e: Exception) { null }

/**
 * Live camera preview with the detection / calibration overlay. Polls the latest JPEG snapshot
 * about three times per second while the scanner runs and draws dart tips, flight lines, labels,
 * confidence, the board candidate outline, manual calibration points and the camera guide.
 */
@Composable
fun CameraPreview(
    app: DartLensApp,
    state: ScanUiState,
    modifier: Modifier = Modifier,
    showGuide: Boolean = true,
    manualMode: Boolean = false,
    manualPoints: List<Pair<Double, Double>> = emptyList(),
    onTap: ((Double, Double) -> Unit)? = null
) {
    val accent = LocalAccent.current
    val pal = LocalPalette.current
    var snapshot by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(state.scanning) {
        while (state.scanning) {
            val jpg = app.coordinator.snapshotJpeg()
            if (jpg != null) {
                val bmp = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(jpg, 0, jpg.size) }
                if (bmp != null) snapshot = bmp
            }
            delay(300)
        }
    }
    val ringColor = when {
        !state.scanning || !showGuide -> pal.line
        state.guideOk -> accent
        else -> pal.bad
    }
    Box(
        modifier.background(Color.Black, RoundedCornerShape(14.dp)).border(2.dp, ringColor, RoundedCornerShape(14.dp))
            .pointerInput(manualMode, onTap) {
                detectTapGestures { off ->
                    if (manualMode && onTap != null && size.width > 0 && size.height > 0) {
                        onTap((off.x / size.width).toDouble().coerceIn(0.0, 1.0), (off.y / size.height).toDouble().coerceIn(0.0, 1.0))
                    }
                }
            }
    ) {
        val bmp = snapshot
        if (bmp != null) Image(bmp.asImageBitmap(), contentDescription = "Camera preview", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Text(if (state.scanning) "Waiting for camera frames…" else "Camera is off", color = pal.muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.Center))
        Canvas(Modifier.fillMaxSize()) {
            fun text(t: String, x: Float, y: Float, color: Int, sizePx: Float) {
                val paint = android.graphics.Paint()
                paint.color = color
                paint.textSize = sizePx
                paint.isAntiAlias = true
                paint.isFakeBoldText = true
                drawContext.canvas.nativeCanvas.drawText(t, x, y, paint)
            }
            // Auto-fitted guide ring: follows the detected board wherever it is in the view.
            if (showGuide && state.scanning) {
                val cx = (state.guideCenterX * size.width).toFloat()
                val cy = (state.guideCenterY * size.height).toFloat()
                val ringColor = if (state.guideOk) accent else pal.bad
                val ringAlpha = if (state.guideOk) 0.85f else 0.75f
                if (state.guideFitted && state.guideRadiusX > 0.0 && state.guideRadiusY > 0.0) {
                    val rx = (state.guideRadiusX * size.width).toFloat()
                    val ry = (state.guideRadiusY * size.height).toFloat()
                    drawOval(ringColor, topLeft = Offset(cx - rx, cy - ry), size = Size(rx * 2f, ry * 2f), style = Stroke(2.5f), alpha = ringAlpha)
                } else {
                    val r = minOf(size.width, size.height) * 0.36f
                    drawCircle(ringColor, radius = r, center = Offset(cx, cy), style = Stroke(2.5f), alpha = ringAlpha)
                }
                drawCircle(Color.White, radius = 3f, center = Offset(cx, cy))
            }
            // Detected board waiting for confirmation: outer board edge, double ring, centre and 20 marker.
            state.calCandidate?.let { cand ->
                val oc = if (cand.acceptable) accent else pal.warn
                fun drawPoly(poly: List<Pair<Double, Double>>, color: Color, width: Float) {
                    for (i in poly.indices) {
                        val a = poly[i]; val b = poly[(i + 1) % poly.size]
                        drawLine(color, Offset((a.first * size.width).toFloat(), (a.second * size.height).toFloat()), Offset((b.first * size.width).toFloat(), (b.second * size.height).toFloat()), strokeWidth = width)
                    }
                }
                drawPoly(cand.boardOutline, Color.White.copy(alpha = 0.7f), 1.4f)
                drawPoly(cand.outline, oc, 2.6f)
                val cc = Offset((cand.center.first * size.width).toFloat(), (cand.center.second * size.height).toFloat())
                drawCircle(oc, radius = 5f, center = cc, style = Stroke(2f))
                val t20 = Offset((cand.top20.first * size.width).toFloat(), (cand.top20.second * size.height).toFloat())
                drawLine(oc, cc, t20, strokeWidth = 2f)
                drawCircle(oc, radius = 8f, center = t20, style = Stroke(2.5f))
                text("20", t20.x + 10f, t20.y + 9f, android.graphics.Color.WHITE, 22f)
            }
            // Manual calibration points.
            manualPoints.forEachIndexed { i, p ->
                val o = Offset((p.first * size.width).toFloat(), (p.second * size.height).toFloat())
                drawCircle(pal.warn, radius = 7f, center = o, style = Stroke(2f))
                drawCircle(pal.warn, radius = 2.5f, center = o)
                text((i + 1).toString(), o.x + 9f, o.y - 6f, android.graphics.Color.WHITE, 20f)
            }
            // Darts: tip marker, flight line, label and confidence.
            @Suppress("UNUSED_VARIABLE") val accentArgb = accent.toArgb()
            for (d in state.activeDarts + state.pending) {
                val tx = (d.tipNormX * size.width).toFloat(); val ty = (d.tipNormY * size.height).toFloat()
                val fx = (d.flightNormX * size.width).toFloat(); val fy = (d.flightNormY * size.height).toFloat()
                val color = when {
                    d.autoAccepted -> accent
                    d.recovered -> pal.info
                    else -> pal.warn
                }
                drawLine(color, Offset(fx, fy), Offset(tx, ty), strokeWidth = 2.5f)
                drawCircle(color, radius = 6f, center = Offset(tx, ty), style = Stroke(2.5f))
                drawCircle(color, radius = 2f, center = Offset(tx, ty))
                drawLine(color, Offset(tx - 9f, ty), Offset(tx + 9f, ty), strokeWidth = 1.2f)
                drawLine(color, Offset(tx, ty - 9f), Offset(tx, ty + 9f), strokeWidth = 1.2f)
                val label = "${d.label} ${(d.confidence * 100).toInt()}%"
                drawRect(Color(0xCC111214), topLeft = Offset(tx + 8f, ty - 20f), size = Size(label.length * 7.8f + 8f, 17f))
                text(label, tx + 12f, ty - 7f, android.graphics.Color.WHITE, 20f)
            }
        }
        Text(
            when {
                manualMode -> "Tap point ${manualPoints.size + 1} of 5 (${listOf("bull", "D20 top", "D6 right", "D3 bottom", "D11 left")[manualPoints.size.coerceAtMost(4)]})"
                state.scanning -> if (state.guideOk) "Board framed" else "Adjust camera: ${state.guideMessage}"
                else -> "Preview"
            },
            color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Color(0xB3111214), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
            textAlign = TextAlign.Start
        )
    }
}

/** Small helper to show a dart row with confidence sub-scores. */
@Composable
fun DartSummaryRow(d: DartView, trailing: @Composable (() -> Unit)? = null) {
    val accent = LocalAccent.current
    val pal = LocalPalette.current
    val color = when {
        d.autoAccepted -> accent
        d.recovered -> pal.info
        else -> pal.warn
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("${d.label} · ${(d.confidence * 100).toInt()} %", color = color, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(
                "detect ${(d.detectionConfidence * 100).toInt()}% · tip ${(d.tipConfidence * 100).toInt()}% · cal ${(d.calibrationConfidence * 100).toInt()}% · score ${(d.scoreConfidence * 100).toInt()}%" +
                    (if (d.recovered) " · recovered" else "") + (if (d.occluded) " · partly hidden" else ""),
                color = pal.muted, fontSize = 10.sp
            )
            Text("x ${"%.1f".format(java.util.Locale.US, d.boardXmm)} mm, y ${"%.1f".format(java.util.Locale.US, d.boardYmm)} mm · margin ${"%.1f".format(java.util.Locale.US, d.boundaryDistanceMm)} mm · ${d.calibrationStatus}", color = pal.muted, fontSize = 10.sp)
        }
        if (trailing != null) trailing()
    }
}
