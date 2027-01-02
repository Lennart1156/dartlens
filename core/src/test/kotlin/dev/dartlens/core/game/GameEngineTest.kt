package dev.dartlens.core.game

import dev.dartlens.core.geometry.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameEngineTest {

    private fun t(s: String): DartThrow = DartThrow(Segment.fromLabel(s)!!, ThrowSource.MANUAL)

    private fun play(config: GameConfig, labels: List<String>): GameState =
        GameEngine.replay(config, labels.map { t(it) })

    // ---------- 501 / 301 ----------

    @Test
    fun turnRotationAndScoreSubtraction() {
        val cfg = GameConfig(GameMode.X01_501, listOf("A", "B"))
        val s = play(cfg, listOf("T20", "S20", "S20"))
        assertEquals(401, s.players[0].score)
        assertEquals(501, s.players[1].score)
        assertEquals(1, s.currentPlayer)
        assertEquals(0, s.turnDart)
        assertEquals(1, s.turns.size)
        assertEquals(100, s.turns[0].scored)
        assertFalse(s.finished)
    }

    @Test
    fun doubleOutCheckoutWinsTheGame() {
        val cfg = GameConfig(GameMode.X01_301, listOf("A", "B"), doubleOut = true)
        // A: 301 - 180 = 121; then 121 - 60 - 20 - 1 = 40; then D20 = 0
        val s = play(cfg, listOf(
            "T20", "T20", "T20",
            "MISS", "MISS", "MISS",
            "T20", "S20", "S1",
            "MISS", "MISS", "MISS",
            "D20"
        ))
        assertTrue(s.finished)
        assertEquals(0, s.winner)
        assertEquals(0, s.players[0].score)
        assertTrue(s.turns.last().checkout)
        assertEquals("CHECKOUT", s.lastEvent)
        // Further throws are rejected.
        val (after, outcome) = GameEngine.applyThrow(s, t("S20"))
        assertFalse(outcome.accepted)
        assertEquals(s, after)
    }

    @Test
    fun reachingZeroWithSingleIsBustWithDoubleOut() {
        val cfg = GameConfig(GameMode.X01_301, listOf("A", "B"), doubleOut = true)
        // A: 301 - 180 = 121. B misses. A: T20 (61), T20 (1) -> leaving 1 with double-out busts immediately.
        val s = play(cfg, listOf("T20", "T20", "T20", "MISS", "MISS", "MISS", "T20", "T20"))
        assertFalse(s.finished)
        assertEquals(121, s.players[0].score)
        val bust = s.turns.first { it.playerIndex == 0 && it.bust }
        assertEquals(listOf("T20", "T20"), bust.darts.map { it.label })
        assertEquals(1, s.currentPlayer)
    }

    @Test
    fun bustWhenOvershootingOrLeavingOne() {
        val cfg = GameConfig(GameMode.X01_301, listOf("A", "B"), doubleOut = true)
        // A scores 180 (score 121). Then T20 T20 T20 = 180 > 121 -> bust on third dart, score stays 121, turn passes to B.
        var s = play(cfg, listOf("T20", "T20", "T20", "MISS", "MISS", "MISS"))
        assertEquals(0, s.currentPlayer)
        assertEquals(121, s.players[0].score)
        // 121 left: T20 (61), S20 (41), T20 -> -19: overshoot bust on the third dart.
        s = play(cfg, listOf("T20", "T20", "T20", "MISS", "MISS", "MISS", "T20", "S20", "T20"))
        assertEquals("bust score stays", 121, s.players[0].score)
        assertEquals(1, s.currentPlayer)
        val bustTurn = s.turns.first { it.playerIndex == 0 && it.bust }
        assertEquals(0, bustTurn.scored)
        assertEquals(121, bustTurn.startScore)
        assertEquals(121, bustTurn.endScore)
        assertEquals(listOf("T20", "S20", "T20"), bustTurn.darts.map { it.label })
        assertEquals("BUST", s.lastEvent)

        // Leaving 1 with double-out is a bust: 121 -> 61 -> 1 (T20) busts immediately on the second dart.
        val s2 = play(cfg, listOf("T20", "T20", "T20", "MISS", "MISS", "MISS", "T20", "T20"))
        assertEquals(121, s2.players[0].score)
        val bust2 = s2.turns.last()
        assertTrue(bust2.bust)
        assertEquals(listOf("T20", "T20"), bust2.darts.map { it.label })
        assertEquals(1, s2.currentPlayer)
    }

    @Test
    fun doubleOutDisabledAllowsSingleOut() {
        val cfg = GameConfig(GameMode.X01_301, listOf("A"), doubleOut = false)
        val s = play(cfg, listOf("T20", "T20", "T20", "T20", "T20", "S1"))
        // 300 + 1 = 301 -> checkout with a single.
        assertTrue(s.finished)
        assertEquals(0, s.winner)
        assertTrue(s.turns.last().checkout)
    }

    @Test
    fun bustMidTurnEndsTurnImmediately() {
        val cfg = GameConfig(GameMode.X01_301, listOf("A", "B"), doubleOut = true)
        // A: 301 - 180 = 121, B misses. Second turn: T20 -> 61, then T20 -> 1 which is a bust in double-out.
        val s = play(cfg, listOf("T20", "T20", "T20", "MISS", "MISS", "MISS", "T20", "T20"))
        assertEquals(0, s.turnDart)
        assertEquals(1, s.currentPlayer)
        val last = s.turns.last()
        assertTrue(last.bust)
        assertEquals(2, last.darts.size)
        assertEquals(121, s.players[0].score)
        assertEquals("BUST", s.lastEvent)
    }

    // ---------- Cricket ----------

    @Test
    fun cricketMarksPointsAndClosing() {
        val cfg = GameConfig(GameMode.CRICKET, listOf("A", "B"))
        // A turn 1: T20 closes 20 (no points), S20 scores 20 because B is still open, MISS.
        var s = play(cfg, listOf("T20", "S20", "MISS"))
        assertEquals(listOf(3, 0, 0, 0, 0, 0, 0), s.players[0].marks)
        assertEquals(20, s.players[0].points)
        assertEquals(1, s.currentPlayer)
        // B turn 1: misses. A turn 2: S20 scores another 20.
        s = play(cfg, listOf("T20", "S20", "MISS", "MISS", "MISS", "MISS", "S20", "MISS", "MISS"))
        assertEquals(40, s.players[0].points)
        // B turn 2: T20 closes 20 (no points), S20 scores nothing (A already closed), MISS.
        s = play(cfg, listOf("T20", "S20", "MISS", "MISS", "MISS", "MISS", "S20", "MISS", "MISS", "T20", "S20", "MISS"))
        assertEquals(listOf(3, 0, 0, 0, 0, 0, 0), s.players[1].marks)
        assertEquals(0, s.players[1].points)
        // A turn 3: T19 closes 19, D19 scores 2 * 19 = 38 (B has 19 open), MISS.
        s = play(cfg, listOf("T20", "S20", "MISS", "MISS", "MISS", "MISS", "S20", "MISS", "MISS", "T20", "S20", "MISS", "T19", "D19", "MISS"))
        assertEquals(78, s.players[0].points)
        assertEquals(3, s.players[0].marks[1])
    }

    @Test
    fun cricketWinNeedsAllClosedAndStrictlyHighestPoints() {
        val cfg = GameConfig(GameMode.CRICKET, listOf("A", "B"))
        // A closes everything without scoring; B scores 20s on 20 while open. A must not win while tied or behind.
        val bMiddle = ArrayList<String>()
        // Turn 1 (A): T20, T19, T18
        bMiddle += listOf("T20", "T19", "T18")
        // Turn 1 (B): S20, S20, S20 -> B 60 points (A closed 20, B open before: B's own marks accumulate; not points)
        bMiddle += listOf("MISS", "MISS", "MISS")
        // Let's craft simpler: B scores 20s after closing 20 first: B T20 (closes), then S20 (A closed 20 too → no score). Hmm.
        // A closes 20..15 and bull quickly; B scores on 19 while A is still open on 19.
        val labels = listOf(
            // A turn 1: close 20, 19, 18
            "T20", "T19", "T18",
            // B turn 1
            "MISS", "MISS", "MISS",
            // A turn 2: close 17, 16, 15
            "T17", "T16", "T15",
            // B turn 2: B closes 20, no points
            "T20", "MISS", "MISS",
            // A turn 3: inner bull (2 marks) + outer bull (1 mark) closes bull; 0 points each -> tie, no win
            "BULL", "25", "MISS",
            // B turn 3
            "MISS", "MISS", "MISS"
        )
        val s = play(cfg, labels)
        assertFalse("tie must not win", s.finished)
        assertTrue(s.players[0].marks.all { it == 3 })
        assertEquals(0, s.currentPlayer) // A's turn again
        // A cannot score on closed numbers while B is open on 19? B has 19 open (never hit 19). A has 19 closed: hitting 19 scores 19 per mark!
        val s2 = play(cfg, labels + listOf("S19"))
        assertEquals(19, s2.players[0].points) // extra mark scores because B still has 19 open
        assertTrue("all closed and strictly ahead", s2.finished)
        assertEquals(0, s2.winner)
    }

    @Test
    fun cricketBullMarks() {
        val cfg = GameConfig(GameMode.CRICKET, listOf("A", "B"))
        val s = play(cfg, listOf("BULL", "25", "MISS"))
        // Inner bull = 2 marks, outer bull = 1 mark -> closed.
        assertEquals(3, s.players[0].marks[6])
        assertFalse(s.finished)
    }

    // ---------- Count Up ----------

    @Test
    fun countUpCompletesAfterConfiguredRounds() {
        val cfg = GameConfig(GameMode.COUNT_UP, listOf("A", "B"), countUpRounds = 1)
        val s = play(cfg, listOf("T20", "S20", "S20", "S5", "S5", "S5"))
        assertTrue(s.finished)
        assertEquals(0, s.winner)
        assertEquals(100, s.players[0].score)
        assertEquals(15, s.players[1].score)
        assertEquals(6, s.dartsThrownTotal)
    }

    // ---------- Around the Clock ----------

    @Test
    fun aroundTheClockRequiresTargetsInOrder() {
        val cfg = GameConfig(GameMode.AROUND_THE_CLOCK, listOf("A"), atcIncludeBull = false)
        val s0 = play(cfg, listOf("S2", "S1", "T1"))
        // S2 ignored, S1 hits target 1, T1 does not hit target 2.
        assertEquals(1, s0.players[0].atcProgress)
        assertFalse(s0.finished)
        // Winning sequence: hit 1..20 in order.
        // Hitting 1..20 in order wins (the last target, 20, ends the game on that dart).
        val winSeq = (1..20).map { "S$it" }
        val w = play(cfg, winSeq)
        assertTrue(w.finished)
        assertEquals(0, w.winner)
        assertEquals(20, w.players[0].atcProgress)
        // Any ring counts for the target, and a wrong number is ignored.
        val partial = play(cfg, listOf("D1", "MISS", "S3", "T2"))
        assertEquals(2, partial.players[0].atcProgress)
    }

    @Test
    fun aroundTheClockWithBullRequiresBullLast() {
        val cfg = GameConfig(GameMode.AROUND_THE_CLOCK, listOf("A"), atcIncludeBull = true)
        val seq = (1..20).map { "S$it" } + "BULL"
        val s = play(cfg, seq)
        assertTrue(s.finished)
        assertEquals(21, s.players[0].atcProgress)
        val noBull = play(cfg, (1..20).map { "S$it" })
        assertFalse(noBull.finished)
        assertEquals(20, noBull.players[0].atcProgress)
    }

    // ---------- Undo, stats, checkout ----------

    @Test
    fun undoByReplayRestoresPreviousState() {
        val cfg = GameConfig(GameMode.X01_501, listOf("A", "B"))
        // A: T20 + S20 + S5 = 85 (score 416), B: T19 (turn dart 1).
        val throws = listOf("T20", "S20", "S5", "T19").map { t(it) }
        val full = GameEngine.replay(cfg, throws)
        val undone = GameEngine.replay(cfg, throws.dropLast(1))
        assertEquals(416, full.players[0].score)
        assertEquals(444, full.players[1].score)
        assertEquals(1, full.currentPlayer)
        assertEquals(1, full.turnDart)
        assertEquals(listOf("T19"), full.turnDarts.map { it.label })
        assertEquals(1, undone.currentPlayer)
        assertEquals(0, undone.turnDart)
        assertEquals(501, undone.players[1].score)
        assertEquals(416, undone.players[0].score)
        assertEquals(1, undone.turns.size)
        assertEquals(emptyList<Segment>(), undone.turnDarts)
    }

    @Test
    fun matchStatistics() {
        val cfg = GameConfig(GameMode.X01_501, listOf("A", "B"))
        val throws = listOf(
            "T20", "T20", "T20", // A: 180 -> 321 left
            "S20", "S20", "S20", // B: 60
            "T20", "T20", "T20", // A: 180 -> 141 left
            "MISS", "MISS", "MISS", // B
            "T20", "T19", "D12" // A: 60 + 57 + 24 = 141 -> checkout
        ).map { t(it) }
        val s = GameEngine.replay(cfg, throws)
        assertTrue(s.finished)
        assertEquals(0, s.winner)
        val stats = MatchStats.compute(s)
        val a = stats[0]
        val b = stats[1]
        assertEquals(9, a.dartsThrown)
        assertEquals(501, a.scored)
        assertEquals(501 * 3.0 / 9, a.average, 1e-9)
        assertEquals(2, a.count180s)
        assertEquals(3, a.count100Plus) // 180, 180, 141
        assertEquals(141, a.highestCheckout)
        assertEquals(1, a.checkouts)
        assertEquals(6, b.dartsThrown)
        assertEquals(60, b.scored)
        assertEquals(0, b.count180s)
    }

    @Test
    fun checkoutCalculatorFindsValidRoutes() {
        assertEquals("T20 T20 BULL", CheckoutCalculator.suggest(170)!!.label)
        assertEquals("T20 D20", CheckoutCalculator.suggest(100)!!.label)
        assertEquals("D20", CheckoutCalculator.suggest(40)!!.label)
        assertEquals("BULL", CheckoutCalculator.suggest(50)!!.label)
        assertEquals("D1", CheckoutCalculator.suggest(2)!!.label)
        assertNull(CheckoutCalculator.suggest(1))
        assertNull(CheckoutCalculator.suggest(170, 2))
        assertEquals("S1 D1", CheckoutCalculator.suggest(3)!!.label)
        // Every score 2..170 is finishable in 3 darts except the known bogey numbers.
        val bogey = setOf(159, 162, 163, 165, 166, 168, 169)
        for (score in 2..170) {
            val route = CheckoutCalculator.suggest(score, 3, true)
            if (score in bogey) {
                assertNull("bogey $score", route)
            } else {
                assertNotNull("finish for $score", route)
                val sum = route!!.darts.sumOf { it.score }
                assertEquals("route sum for $score", score, sum)
                assertTrue("route for $score ends on a double", route.darts.last().isDouble)
                assertTrue("route for $score uses <= 3 darts", route.darts.size <= 3)
            }
        }
        // Independent brute force: compare the calculator with every combination of three darts.
        val all = ArrayList<Segment>()
        for (n in 1..20) { all.add(Segment.single(n)); all.add(Segment.double(n)); all.add(Segment.triple(n)) }
        all.add(Segment.OUTER_BULL); all.add(Segment.INNER_BULL); all.add(Segment.MISS)
        val bruteDoubleOut = HashSet<Int>()
        val bruteAnyOut = HashSet<Int>()
        for (a in all) for (b in all) for (c in all) {
            if (c.isMiss) continue
            val sum = a.score + b.score + c.score
            if (sum in 1..170) {
                bruteAnyOut.add(sum)
                if (c.isDouble) bruteDoubleOut.add(sum)
            }
        }
        // Compare the calculator with brute force for every score 2..170.
        for (score in 2..170) {
            val r = CheckoutCalculator.suggest(score, 3, true)
            if (score in bruteDoubleOut) {
                assertNotNull("finish for $score", r)
                assertEquals(score, r!!.darts.sumOf { it.score })
                assertTrue(r.darts.last().isDouble)
                assertTrue(r.darts.size <= 3)
            } else {
                assertNull("no 3-dart double-out finish for $score", r)
            }
            val rAny = CheckoutCalculator.suggest(score, 3, false)
            if (score in bruteAnyOut) {
                assertNotNull("non-double-out finish for $score", rAny)
                assertEquals(score, rAny!!.darts.sumOf { it.score })
                assertTrue(rAny.darts.size <= 3)
            } else {
                assertNull("no non-double-out finish for $score", rAny)
            }
        }
    }

    @Test
    fun singlePlayerGamesWork() {
        val cfg = GameConfig(GameMode.X01_301, listOf("Solo"), doubleOut = true)
        // 301 - 180 = 121; turn 2: T20 (61), T19 (4), D1 (2) -> 2 left; next turn D1 checks out.
        val s = play(cfg, listOf("T20", "T20", "T20", "T20", "T19", "D1"))
        assertFalse(s.finished)
        assertEquals(0, s.currentPlayer)
        assertEquals(2, s.players[0].score)
        val s2 = play(cfg, listOf("T20", "T20", "T20", "T20", "T19", "D1", "D1"))
        assertTrue(s2.finished)
        assertEquals(0, s2.winner)
        assertEquals(3, s2.turns.size)
        assertTrue(s2.turns.last().checkout)
        val stats = MatchStats.compute(s2)
        assertEquals(7, stats[0].dartsThrown)
        assertEquals(301, stats[0].scored)
        assertEquals(2, stats[0].highestCheckout)
    }
}
