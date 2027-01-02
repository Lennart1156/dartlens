package dev.dartlens.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.data.StatsRepository
import dev.dartlens.core.game.CareerStats
import dev.dartlens.core.game.GameMode
import dev.dartlens.core.game.MatchSummary
import dev.dartlens.core.game.RecordedMatch
import dev.dartlens.core.game.SegmentHit
import dev.dartlens.core.game.StatsEngine
import dev.dartlens.core.game.StatsFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private fun f1(v: Double): String = "%.1f".format(Locale.US, v)
private fun f0(v: Double): String = "%.0f".format(Locale.US, v)
private val DIST_LABELS = listOf("0", "1-39", "40-59", "60-79", "80-99", "100-119", "120-139", "140-159", "160-179", "180")

@Composable
private fun MiniLineChart(values: List<Float>, modifier: Modifier = Modifier, label: String = "") {
    val accent = LocalAccent.current
    val pal = LocalPalette.current
    if (values.size < 2) { Text("Not enough recorded matches for a trend yet.", color = pal.muted, fontSize = 11.sp); return }
    val minV = (values.minOrNull() ?: 0f) * 0.9f
    val maxV = ((values.maxOrNull() ?: 1f) * 1.08f).coerceAtLeast(minV + 1f)
    Column {
        if (label.isNotEmpty()) Row { Text(label, color = pal.muted, fontSize = 11.sp, modifier = Modifier.weight(1f)); Text("${f1(values.last().toDouble())} (last)", color = pal.text, fontSize = 11.sp) }
        Canvas(modifier.fillMaxWidth().height(64.dp)) {
            val p = Path()
            values.forEachIndexed { i, v ->
                val x = size.width * i / (values.size - 1)
                val y = size.height * (1f - (v - minV) / (maxV - minV))
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            drawPath(p, accent, style = Stroke(width = 2.5f))
            values.forEachIndexed { i, v ->
                val x = size.width * i / (values.size - 1)
                val y = size.height * (1f - (v - minV) / (maxV - minV))
                drawCircle(accent, radius = 3f, center = Offset(x, y))
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    val pal = LocalPalette.current
    Column(modifier.padding(vertical = 3.dp)) {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = pal.text)
        Text(label, color = pal.muted, fontSize = 10.sp)
    }
}

@Composable
private fun HeatCell(label: String, hits: Map<String, Int>, max: Int, bottom: Boolean) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    val n = hits[label] ?: 0
    val alpha = if (n <= 0) 0f else 0.22f + 0.72f * n / max
    Box(
        Modifier.padding(vertical = 1.dp).size(18.dp)
            .background(if (n > 0) accent.copy(alpha = alpha) else pal.panel2, RoundedCornerShape(3.dp)),
        contentAlignment = Alignment.Center
    ) { Text(if (n > 0) n.toString().take(2) else "", color = if (n > 0) pal.text else pal.muted, fontSize = 7.sp) }
}

@Composable
private fun HitMap(segments: List<SegmentHit>) {
    val pal = LocalPalette.current
    val hits = segments.associate { it.label to it.hits }
    val max = (segments.maxOfOrNull { it.hits } ?: 0).coerceAtLeast(1)
    val order = listOf(20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5)
    Spacer(Modifier.height(6.dp))
    Text("Hit map (darts by target, darker = more hits)", color = pal.muted, fontSize = 11.sp)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        order.forEach { n ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$n", color = pal.muted, fontSize = 8.sp)
                HeatCell("T$n", hits, max, false)
                HeatCell("D$n", hits, max, false)
                HeatCell("S$n", hits, max, true)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("B", color = pal.muted, fontSize = 8.sp)
            HeatCell("BULL", hits, max, false)
            HeatCell("25", hits, max, false)
            HeatCell("MISS", hits, max, true)
        }
    }
    Text("Rows: T (triple), D (double), S (single); B: BULL, 25, MISS. Total darts: ${segments.sumOf { it.hits }}", color = pal.muted, fontSize = 10.sp)
}

@Composable
private fun CareerCard(c: CareerStats) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    PanelCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(c.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = pal.text, modifier = Modifier.weight(1f))
            StatusChip("${c.matchesPlayed} matches", if (c.matchesPlayed > 0) accent else pal.muted)
        }
        Text("${c.wins} wins · ${c.matchesFinished} finished · win rate ${f1(c.winRate)} %", color = pal.muted, fontSize = 11.sp)
        Row(Modifier.fillMaxWidth()) {
            Metric("3-dart avg", f1(c.threeDartAverage), Modifier.weight(1f))
            Metric("First 9 avg", f1(c.firstNineAverage), Modifier.weight(1f))
            Metric("Checkout %", f1(c.checkoutPercent), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("Highest checkout", c.highestCheckout.toString(), Modifier.weight(1f))
            Metric("180s", c.count180s.toString(), Modifier.weight(1f))
            Metric("140+", c.count140Plus.toString(), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("100+", c.count100Plus.toString(), Modifier.weight(1f))
            Metric("Double accuracy", f1(c.doubleAccuracy) + " %", Modifier.weight(1f))
            Metric("Darts thrown", c.dartsThrown.toString(), Modifier.weight(1f))
        }
        Text("${c.checkouts}/${c.checkoutAttempts} checkouts · ${c.doubleHits}/${c.doubleAttempts} doubles · ${c.practiceHits}/${c.practiceAttempts} practice hits (${f1(c.practiceAccuracy)} %) · ${c.bulls} bulls", color = pal.muted, fontSize = 11.sp)
        if (c.doubleTargets.isNotEmpty()) {
            val ranked = c.doubleTargets.sortedByDescending { it.percent }
            val enough = ranked.filter { it.attempts >= 2 }.ifEmpty { ranked }
            Text("Best doubles: " + enough.take(3).joinToString(" · ") { "${it.label} ${f0(it.percent)} % (${it.hits}/${it.attempts})" }, color = pal.muted, fontSize = 11.sp)
            if (enough.size > 1) Text("Worst doubles: " + enough.takeLast(3).reversed().joinToString(" · ") { "${it.label} ${f0(it.percent)} % (${it.hits}/${it.attempts})" }, color = pal.muted, fontSize = 11.sp)
        }
        if (c.bestLegDarts > 0) Text("Shortest leg: ${c.bestLegDarts} darts (fewest darts in a won leg)", color = pal.muted, fontSize = 11.sp)
        if (c.segments.isNotEmpty()) HitMap(c.segments)
        if (c.distribution.any { it > 0 }) {
            Spacer(Modifier.height(6.dp))
            Text("Scoring distribution (per visit)", color = pal.muted, fontSize = 11.sp)
            val max = (c.distribution.maxOrNull() ?: 1).coerceAtLeast(1)
            Row(Modifier.fillMaxWidth().height(70.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                c.distribution.forEachIndexed { i, n ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height((46 * n / max).coerceAtLeast(if (n > 0) 2 else 0).dp).background(if (i >= 7) accent else accent.copy(alpha = 0.45f), RoundedCornerShape(2.dp)))
                        Text(DIST_LABELS.getOrElse(i) { "" }, color = pal.muted, fontSize = 7.sp, maxLines = 1)
                    }
                }
            }
        }
        if (c.history.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("Performance history (X01 / Count Up matches)", color = pal.muted, fontSize = 11.sp)
            MiniLineChart(c.history.takeLast(20).map { it.average.toFloat() }, label = "3-dart average")
            MiniLineChart(c.history.takeLast(20).map { it.checkoutPercent.toFloat() }, label = "Checkout %")
        }
        if (c.byMode.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            c.byMode.forEach { m ->
                InfoRow(m.mode.displayName, "${m.matches} matches · avg ${f1(m.average)} · ${m.wins} wins")
            }
        }
    }
}

@Composable
fun StatsTab(app: DartLensApp, onOpenHistory: () -> Unit) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    var matches by remember { mutableStateOf(emptyList<RecordedMatch>()) }
    var range by remember { mutableStateOf("all") }
    var modeFilter by remember { mutableStateOf<GameMode?>(null) }
    var playerFilter by remember { mutableStateOf<String?>(null) }
    var matchFilter by remember { mutableStateOf<Long?>(null) }
    var compare by remember { mutableStateOf(listOf<String>()) }
    var tick by remember { mutableStateOf(0) }

    LaunchedEffect(tick) {
        matches = withContext(Dispatchers.IO) {
            val games = app.db.games().listNow()
            val throws = app.db.games().allThrowsNow()
            StatsRepository.recordedMatches(games, throws)
        }
    }
    val names = remember(matches) { StatsEngine.playerNames(matches) }
    val now = System.currentTimeMillis()
    val fromMs = when (range) { "7" -> now - 7L * 86400_000; "30" -> now - 30L * 86400_000; "90" -> now - 90L * 86400_000; else -> null }
    val filter = StatsFilter(fromMs = fromMs, mode = modeFilter, player = playerFilter, matchId = matchFilter)
    val filtered = StatsEngine.filterMatches(matches, filter)
    val career = remember(filtered, tick) { StatsEngine.career(filtered) }
    val comparison = remember(filtered, compare, tick) { StatsEngine.compare(filtered, compare, filter.copy(player = null)) }
    val summaries = remember(matches) { StatsEngine.summaries(matches) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenTitle("Statistics", "Calculated only from recorded matches")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = { tick++ }) { Text("Refresh") }
            OutlinedButton(onClick = onOpenHistory, modifier = Modifier.weight(1f)) { Text("Match history (${summaries.size})") }
        }
        PanelCard {
            CardTitle("Filters", trailing = { if (range != "all" || modeFilter != null || playerFilter != null || matchFilter != null) TextButton(onClick = { range = "all"; modeFilter = null; playerFilter = null; matchFilter = null }) { Text("Clear", fontSize = 12.sp) } })
            Text("Date", color = pal.muted, fontSize = 11.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("all" to "All time", "7" to "Last 7 days", "30" to "Last 30 days", "90" to "Last 90 days").forEach { (k, l) ->
                    FilterChip(selected = range == k, onClick = { range = k }, label = { Text(l, fontSize = 11.sp) })
                }
            }
            Text("Game mode", color = pal.muted, fontSize = 11.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = modeFilter == null, onClick = { modeFilter = null }, label = { Text("All modes", fontSize = 11.sp) })
                GameMode.values().forEach { m -> FilterChip(selected = modeFilter == m, onClick = { modeFilter = m }, label = { Text(m.displayName, fontSize = 11.sp) }) }
            }
            Text("Player", color = pal.muted, fontSize = 11.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = playerFilter == null, onClick = { playerFilter = null }, label = { Text("All players", fontSize = 11.sp) })
                names.forEach { n -> FilterChip(selected = playerFilter == n, onClick = { playerFilter = if (playerFilter == n) null else n }, label = { Text(n, fontSize = 11.sp) }) }
            }
            Text("Match", color = pal.muted, fontSize = 11.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = matchFilter == null, onClick = { matchFilter = null }, label = { Text("All matches", fontSize = 11.sp) })
                summaries.take(12).forEach { s ->
                    FilterChip(selected = matchFilter == s.matchId, onClick = { matchFilter = if (matchFilter == s.matchId) null else s.matchId }, label = { Text("#${s.matchId} ${s.modeName.take(8)}", fontSize = 11.sp) })
                }
            }
            InfoRow("Matches in filter", "${filtered.size} of ${matches.size}")
        }
        if (matches.isEmpty()) {
            PanelCard {
                Text("No statistics yet", fontWeight = FontWeight.SemiBold, color = pal.text, fontSize = 14.sp)
                Text("Play a match or a practice drill. Every number here is replayed from your recorded throws.", color = pal.muted, fontSize = 12.sp)
            }
        }
        if (names.size >= 2) {
            PanelCard {
                CardTitle("Player comparison", trailing = { if (compare.isNotEmpty()) TextButton(onClick = { compare = emptyList() }) { Text("Clear", fontSize = 12.sp) } })
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    names.forEach { n ->
                        FilterChip(selected = n in compare, onClick = {
                            compare = if (n in compare) compare - n else (compare + n).takeLast(3)
                        }, label = { Text(n, fontSize = 11.sp) })
                    }
                }
                if (comparison.isEmpty()) Text("Pick two or three players to compare their recorded statistics.", color = pal.muted, fontSize = 12.sp)
                else {
                    val rows: List<Pair<String, (CareerStats) -> String>> = listOf(
                        "Matches" to { c -> c.matchesPlayed.toString() },
                        "Wins" to { c -> "${c.wins} (${f0(c.winRate)} %)" },
                        "3-dart avg" to { c -> f1(c.threeDartAverage) },
                        "First 9 avg" to { c -> f1(c.firstNineAverage) },
                        "Checkout %" to { c -> "${f1(c.checkoutPercent)} % (${c.checkouts}/${c.checkoutAttempts})" },
                        "Highest checkout" to { c -> c.highestCheckout.toString() },
                        "180s" to { c -> c.count180s.toString() },
                        "100+" to { c -> c.count100Plus.toString() },
                        "Double accuracy" to { c -> "${f1(c.doubleAccuracy)} %" },
                        "Practice accuracy" to { c -> "${f1(c.practiceAccuracy)} %" }
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Text("Metric", color = pal.muted, fontSize = 10.sp, modifier = Modifier.weight(1.1f))
                        comparison.forEach { c -> Text(c.name, color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)) }
                    }
                    rows.forEach { (label, v) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(label, color = pal.muted, fontSize = 11.sp, modifier = Modifier.weight(1.1f))
                            comparison.forEach { c -> Text(v(c), color = pal.text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
        if (career.isNotEmpty()) {
            MiniLineChart(career.first().history.takeLast(20).map { it.average.toFloat() }, label = "Recent performance · ${career.first().name} (3-dart average per match)")
        }
        career.forEach { c -> CareerCard(c) }
        if (matches.isNotEmpty() && career.isEmpty()) PanelCard { Text("No matches match the current filters.", color = pal.muted, fontSize = 12.sp) }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun HistoryScreen(app: DartLensApp, onBack: () -> Unit) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    var matches by remember { mutableStateOf(emptyList<RecordedMatch>()) }
    var summaries by remember { mutableStateOf(emptyList<MatchSummary>()) }
    var tick by remember { mutableStateOf(0) }
    var modeFilter by remember { mutableStateOf<GameMode?>(null) }
    LaunchedEffect(tick) {
        val loaded = withContext(Dispatchers.IO) {
            StatsRepository.recordedMatches(app.db.games().listNow(), app.db.games().allThrowsNow())
        }
        matches = loaded
        summaries = StatsEngine.summaries(loaded)
    }
    val shown = summaries.filter { modeFilter == null || it.mode == modeFilter }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            ScreenTitle("Match History", "${shown.size} recorded matches")
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = modeFilter == null, onClick = { modeFilter = null }, label = { Text("All", fontSize = 11.sp) })
            GameMode.values().forEach { m -> FilterChip(selected = modeFilter == m, onClick = { modeFilter = m }, label = { Text(m.displayName, fontSize = 11.sp) }) }
        }
        if (shown.isEmpty()) PanelCard { Text("No matches recorded yet.", color = pal.muted, fontSize = 12.sp) }
        shown.forEach { s ->
            val m = matches.firstOrNull { it.id == s.matchId }
            val state = remember(m?.id, tick) { m?.replay() }
            PanelCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("#${s.matchId} · ${s.mode.displayName}", fontWeight = FontWeight.SemiBold, color = accent, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    StatusChip(if (s.finished) "Finished" else "In progress", if (s.finished) pal.good else pal.warn)
                }
                Text("${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(s.createdAtMs))} · ${s.playerNames.joinToString(" vs ")}", color = pal.muted, fontSize = 11.sp)
                if (s.winnerName != null) Text("Winner: ${s.winnerName}", color = pal.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                if (state != null) {
                    Text(scoreLine(state), color = pal.text, fontSize = 12.sp)
                    if (m != null) {
                        Text("Throws: " + m.throws.takeLast(12).joinToString(" ") { it.segment.label } + (if (m.throws.size > 12) " …" else ""), color = pal.muted, fontSize = 11.sp)
                        val scanned = m.throws.count { it.source == "SCANNER" }
                        val corrected = m.throws.count { it.source == "CORRECTED" }
                        val manual = m.throws.count { it.source == "MANUAL" }
                        Text("$scanned scanner · $corrected corrected · $manual manual · ${s.throwCount} total", color = pal.muted, fontSize = 10.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
