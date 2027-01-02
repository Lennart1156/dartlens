package dev.dartlens.core.game

import dev.dartlens.core.geometry.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureV32Test {

    private fun t(s: String): DartThrow = DartThrow(Segment.fromLabel(s)!!, ThrowSource.MANUAL)
    private fun play(config: GameConfig, labels: List<String>): GameState = GameEngine.replay(config, labels.map { t(it) })

    private fun record(id: Long, config: GameConfig, labels: List<String>, finished: Boolean, at: Long = 1000L): RecordedMatch =
        RecordedMatch(id, config, config.mode.name, labels.map { RecordedThrow(Segment.fromLabel(it)!!) }, finished = finished, createdAtMs = at)

    @Test
    fun bestLegDartsCountsTheShortestWonLeg() {
        // 40 double out, first to 2 legs.
        // Leg 1: A misses 3, B goes S20 then D10 (2 darts) and wins the leg.
        // Leg 2: B misses 3, A goes S20 then D10 (2 darts) and wins the leg.
        // Leg 3: A goes D20 (1 dart) and wins the match.
        val cfg = GameConfig(GameMode.X01_CUSTOM, listOf("A", "B"), doubleOut = true, startScore = 40, legsToWin = 2)
        val labels = listOf("MISS", "MISS", "MISS", "S20", "D10", "MISS", "MISS", "MISS", "S20", "D10", "D20")
        val s = play(cfg, labels)
        assertTrue(s.finished)
        assertEquals(0, s.winner)
        assertEquals(listOf(1, 2), MatchStats.bestLegDarts(s))

        val m = record(1, cfg, labels, finished = true)
        val career = StatsEngine.career(listOf(m)).associateBy { it.name }
        assertEquals(1, career.getValue("A").bestLegDarts)
        assertEquals(2, career.getValue("B").bestLegDarts)
        assertEquals(2, career.getValue("A").legsWon)
        assertEquals(1, career.getValue("B").legsWon)
        // Shortest leg only applies to won legs, not to the losing darts of an opponent.
        assertTrue(career.getValue("B").bestLegDarts > career.getValue("A").bestLegDarts)
    }

    @Test
    fun segmentHitsCountEveryDartByPlayerIncludingUnfinishedVisit() {
        // 501 double out. A: T20 S20 MISS. B: D20 BULL MISS. A starts the next visit with S5 (no turn record yet).
        val cfg = GameConfig(GameMode.X01_501, listOf("A", "B"))
        val labels = listOf("T20", "S20", "MISS", "D20", "BULL", "MISS", "S5")
        val s = play(cfg, labels)
        assertTrue(!s.finished)
        assertEquals(0, s.currentPlayer)
        assertEquals(listOf(Segment.single(5)), s.turnDarts)

        val m = record(1, cfg, labels, finished = false)
        val career = StatsEngine.career(listOf(m)).associateBy { it.name }
        val a = career.getValue("A")
        val b = career.getValue("B")
        assertEquals(mapOf("MISS" to 1, "S5" to 1, "S20" to 1, "T20" to 1), a.segments.associate { it.label to it.hits })
        assertEquals(mapOf("BULL" to 1, "D20" to 1, "MISS" to 1), b.segments.associate { it.label to it.hits })
        assertEquals(4, a.dartsThrown)
        assertEquals(3, b.dartsThrown)
        assertEquals(a.dartsThrown, a.segments.sumOf { it.hits })
        assertEquals(b.dartsThrown, b.segments.sumOf { it.hits })
        // Labels are sorted, so the list is stable between calls.
        assertEquals(a.segments.map { it.label }, a.segments.map { it.label }.sorted())
    }

    @Test
    fun matchSummaryReportsX01NumbersFromTheFinishedGame() {
        // 501 double out. A: 180, 180, then 141 (T20 T19 D12) to check out. B: three misses per visit.
        val cfg = GameConfig(GameMode.X01_501, listOf("A", "B"))
        val labels = listOf(
            "T20", "T20", "T20", "MISS", "MISS", "MISS",
            "T20", "T20", "T20", "MISS", "MISS", "MISS",
            "T20", "T19", "D12"
        )
        val s = play(cfg, labels)
        assertTrue(s.finished)
        assertEquals(0, s.winner)
        val stats = MatchStats.compute(s)
        val a = stats[0]
        val b = stats[1]
        assertEquals("A", a.name)
        assertEquals(9, a.dartsThrown)
        assertEquals(501, a.scored)
        assertEquals(167.0, a.average, 1e-9)
        assertEquals(2, a.count180s)
        assertEquals(1, a.checkouts)
        assertEquals(1, a.checkoutAttempts)
        assertEquals(100.0, a.checkoutPercent, 1e-9)
        assertEquals(141, a.highestCheckout)
        assertEquals(141, a.scored - 360)
        assertEquals(6, b.dartsThrown)
        assertEquals(0.0, b.average, 1e-9)
        assertTrue(a.won)
        assertTrue(!b.won)
        // The finished match replays to the same state, so a rematch with the same config starts fresh.
        val rematch = GameEngine.newGame(s.config)
        assertEquals(s.config, rematch.config)
        assertTrue(!rematch.finished)
        assertEquals(501, rematch.players[0].score)
        assertEquals(emptyList<TurnRecord>(), rematch.turns)
    }
}
