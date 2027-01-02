package dev.dartlens.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.scan.GameView
import dev.dartlens.core.game.CheckoutCalculator
import dev.dartlens.core.game.GameMode
import dev.dartlens.core.game.MatchStats
import dev.dartlens.core.game.PlayerGameState
import java.util.Locale

@Composable
fun GameTab(app: DartLensApp, game: GameView?) {
    val pal = LocalPalette.current
    val accent = LocalAccent.current
    var message by remember { mutableStateOf<String?>(null) }
    var correcting by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var showTable by remember { mutableStateOf(false) }
    var resumable by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(game?.id, refresh) {
        resumable = kotlinx.coroutines.runBlocking { app.db.games().unfinished().isNotEmpty() }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenTitle("Game", "Score with the camera or by hand")
        message?.let { Text(it, color = accent, fontSize = 12.sp) }
        if (game == null) {
            if (resumable) {
                PanelCard {
                    CardTitle("Unfinished match found")
                    Text("There is a match on this phone that was not finished.", color = pal.muted, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { message = app.coordinator.resumeGame(); refresh++ }, shape = RoundedCornerShape(10.dp)) { Text("Resume match") }
                }
            }
            QuickStartCard(app, onStarted = { msg -> message = msg; refresh++ })
        } else {
            val g = game
            val state = g.state
            PanelCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(g.config.mode.displayName, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = accent, modifier = Modifier.weight(1f))
                    if (g.config.legsToWin > 1 || g.config.setsToWin > 1) StatusChip("Leg ${state.legNumber} · Set ${state.setNumber}", pal.muted)
                    StatusChip("Turn ${state.turnNumber}", pal.muted)
                    if (g.finished) StatusChip("Finished", pal.warn)
                }
                val target = state.practiceTarget
                if (target != null) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusChip("Target: $target", accent)
                        if (state.practiceGoal > 0) StatusChip("Goal ${state.practiceGoal}", pal.muted)
                    }
                }
                Spacer(Modifier.height(8.dp))
                state.players.forEachIndexed { i, p ->
                    val active = i == state.currentPlayer && !g.finished
                    val won = g.finished && state.winner == i
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp)
                            .background(if (active) accent.copy(alpha = 0.10f) else pal.panel2, RoundedCornerShape(12.dp))
                            .border(1.dp, if (active) accent.copy(alpha = 0.55f) else pal.line, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = if (active) accent else pal.text)
                            val sub = ArrayList<String>()
                            if (active) sub.add("Throwing now")
                            if (won) sub.add("Winner")
                            if (g.config.mode.isX01 && g.config.doubleIn && !p.opened && !g.finished) sub.add("Not opened (double in)")
                            if (g.config.legsToWin > 1) sub.add("Legs ${p.legs}")
                            if (g.config.setsToWin > 1) sub.add("Sets ${p.sets}")
                            if (g.config.mode == GameMode.PRACTICE || g.config.mode == GameMode.CHECKOUT_PRACTICE) sub.add("Hits ${p.practiceHits}/${p.practiceAttempts}")
                            if (g.config.mode == GameMode.BOBS_27 && p.eliminated) sub.add("Eliminated")
                            if (sub.isNotEmpty()) Text(sub.joinToString(" · "), color = if (won) pal.warn else pal.muted, fontSize = 11.sp, fontWeight = if (won) FontWeight.SemiBold else FontWeight.Normal)
                        }
                        Text(
                            if (won) "WINNER" else playerScoreText(g.config, p),
                            color = if (won) pal.warn else if (active) accent else pal.text,
                            fontWeight = FontWeight.ExtraBold, fontSize = if (won) 18.sp else 24.sp
                        )
                    }
                }
                if (g.config.mode == GameMode.CRICKET) {
                    val targets = listOf("20", "19", "18", "17", "16", "15", "25")
                    Spacer(Modifier.height(4.dp))
                    state.players.forEach { p ->
                        Text("${p.name}: " + targets.mapIndexed { k, t -> "$t:" + "●".repeat(p.marks.getOrElse(k) { 0 }).padEnd(3, '·') }.joinToString("  "), fontSize = 11.sp, color = pal.muted)
                    }
                }
                if (state.config.mode.isX01 && !g.finished) {
                    val left = 3 - state.turnDart
                    val fav = app.settings.favouriteDouble
                    val routes = CheckoutCalculator.suggestRoutes(state.current.score, left, state.config.outRule, fav, 3)
                    val text = if (routes.isEmpty()) {
                        if (state.current.score <= 170) "No checkout with $left dart${if (left == 1) "" else "s"}" else "Checkout not available yet"
                    } else "Checkout: " + routes.joinToString("  ·  ") { r -> r.darts.joinToString(" ") { it.label } }
                    Spacer(Modifier.height(4.dp))
                    Text(text, color = if (routes.isNotEmpty()) accent else pal.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    if (fav > 0 && routes.isNotEmpty()) Text("Favourite double: ${if (fav == 25) "Bull" else "D$fav"}", color = pal.muted, fontSize = 10.sp)
                    OutlinedButton(
                        onClick = { showTable = !showTable },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp)
                    ) { Text(if (showTable) "Hide checkout table" else "Checkout table (2-170)", fontSize = 11.sp) }
                    if (showTable) {
                        val rows = CheckoutCalculator.table(state.config.outRule, fav)
                        Text(rows.joinToString("\n") { (score, route) -> "$score · ${route.label}" }, color = pal.text, fontSize = 11.sp, lineHeight = 15.sp)
                    }
                }
                state.lastEvent?.let {
                    Spacer(Modifier.height(4.dp))
                    val eventText = when (it) {
                        "CHECKOUT" -> "Checkout!"
                        "BUST" -> "Bust!"
                        "LEG" -> "Leg won"
                        "SET" -> "Set won"
                        else -> it
                    }
                    Text(eventText, color = if (it == "BUST") pal.warn else accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                if (g.lastOutcome?.message != null) Text(g.lastOutcome!!.message!!, color = pal.muted, fontSize = 11.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { message = app.coordinator.undoLastThrow(); refresh++ }, enabled = g.throws.isNotEmpty(), modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 4.dp)) { Text("Undo", fontSize = 12.sp) }
                    OutlinedButton(onClick = { message = app.coordinator.redoLastThrow(); refresh++ }, enabled = app.coordinator.canRedo, modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 4.dp)) { Text("Redo", fontSize = 12.sp) }
                    OutlinedButton(onClick = { correcting = true }, enabled = g.throws.isNotEmpty(), modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 4.dp)) { Text("Correct", fontSize = 12.sp) }
                    OutlinedButton(onClick = { message = app.coordinator.endGame(); refresh++ }, modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 4.dp)) { Text("End", fontSize = 12.sp) }
                }
            }
            if (!g.finished) {
                PanelCard {
                    CardTitle("Manual scoring", trailing = { if (g.config.mode.isX01 && state.config.doubleIn && !state.current.opened) StatusChip("Double in", pal.warn) })
                    Text("Camera can be off. Tap a segment to add a throw for ${state.current.name}.", color = pal.muted, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    for (row in segmentButtonLabels().chunked(6)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            row.forEach { l ->
                                OutlinedButton(
                                    onClick = { message = app.coordinator.manualThrow(l); refresh++ },
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                                    modifier = Modifier.weight(1f).height(34.dp)
                                ) { Text(l, fontSize = 10.sp) }
                            }
                        }
                    }
                }
            }
            PanelCard {
                CardTitle("Throws (${g.throws.size})")
                if (g.throws.isEmpty()) Text("No throws yet. Throw a dart or use the manual keypad.", color = pal.muted, fontSize = 12.sp)
                g.throws.forEachIndexed { i, t ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                        Text("${i + 1}. ${t.segmentLabel} (${t.score})", fontSize = 12.sp, color = pal.text, modifier = Modifier.weight(1f))
                        Text(t.source.lowercase() + " · ${(t.confidence * 100).toInt()} %" + (t.originalLabel?.let { " · was $it" } ?: ""), fontSize = 11.sp, color = pal.muted)
                    }
                }
            }
            if (g.finished) {
                PanelCard {
                    CardTitle("Match finished")
                    Text(state.winner?.let { "${state.players[it].name} wins!" } ?: "Match finished", fontWeight = FontWeight.SemiBold, color = accent, fontSize = 14.sp)
                    if (g.config.mode.isX01) {
                        Spacer(Modifier.height(6.dp))
                        val summary = MatchStats.compute(state)
                        val bestLeg = MatchStats.bestLegDarts(state)
                        Text("Match summary", color = pal.muted, fontSize = 11.sp)
                        summary.forEachIndexed { i, s ->
                            Text(s.name + (if (s.won) " · winner" else "") + (if (i == g.config.botPlayer) " · bot" else ""), color = pal.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            val leg = bestLeg.getOrElse(i) { 0 }
                            val line = "Avg " + "%.1f".format(Locale.US, s.average) +
                                " · checkout ${s.checkouts}/${s.checkoutAttempts} (" + "%.0f".format(Locale.US, s.checkoutPercent) + " %)" +
                                " · high ${s.highestCheckout} · 180s ${s.count180s}" +
                                (if (leg > 0) " · best leg $leg darts" else "")
                            Text(line, color = pal.muted, fontSize = 11.sp)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { message = app.coordinator.rematch(); refresh++ }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) { Text("Rematch", fontSize = 12.sp) }
                        OutlinedButton(onClick = { message = app.coordinator.endGame(); refresh++ }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) { Text("Close and start new", fontSize = 12.sp) }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    if (correcting) {
        SegmentPickerDialog(title = "Correct last throw", onDismiss = { correcting = false }) { label ->
            correcting = false
            message = app.coordinator.correctLastThrow(label)
            refresh++
        }
    }
}

@Suppress("unused")
private fun practiceSummary(config: dev.dartlens.core.game.GameConfig, p: PlayerGameState): String =
    "${p.practiceHits}/${p.practiceAttempts} (${config.practiceDrill.title})"
