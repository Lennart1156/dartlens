package dev.dartlens.core.game

import dev.dartlens.core.geometry.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsEngineTest {

    private fun match(id: Long, cfg: GameConfig, labels: List<String>, createdAtMs: Long, finished: Boolean = true): RecordedMatch {
        val throws = labels.map { DartThrow(Segment.fromLabel(it)!!, ThrowSource.SCANNER) }
        val state = GameEngine.replay(cfg, throws)
        return RecordedMatch(
            id = id, config = cfg, modeName = cfg.mode.name,
            throws = throws.mapIndexed { i, d -> RecordedThrow(segment = d.segment, source = "SCANNER", timestampMs = createdAtMs + i * 1000L) },
            finished = finished || state.finished, createdAtMs = createdAtMs
        )
    }

    @Test
    fun careerStatsComeFromRecordedThrowsOnly() {
        val cfg501 = GameConfig(GameMode.X01_501, listOf("A", "C"), doubleOut = true)
        // A wins 501 in 9 darts: 180, 180, 141. C never scores.
        val m1 = match(1, cfg501, listOf(
            "T20", "T20", "T20",
            "MISS", "MISS", "MISS",
            "T20", "T20", "T20",
            "MISS", "MISS", "MISS",
            "T20", "T19", "D12"
        ), createdAtMs = 1_000_000L)
        val cfg301 = GameConfig(GameMode.X01_301, listOf("A", "B"), doubleOut = true)
        // B wins 301 in 7 darts (180, 60+20+1, D20); A throws two blank visits.
        val m2 = match(2, cfg301, listOf(
            "MISS", "MISS", "MISS",
            "T20", "T20", "T20",
            "MISS", "MISS", "MISS",
            "T20", "S20", "S1",
            "MISS", "MISS", "MISS",
            "D20"
        ), createdAtMs = 2_000_000L)
        val matches = listOf(m1, m2)

        val career = StatsEngine.career(matches).associateBy { it.name }
        val a = career["A"]!!
        assertEquals(2, a.matchesPlayed)
        assertEquals(2, a.matchesFinished)
        assertEquals(1, a.wins)
        assertEquals(50.0, a.winRate, 1e-9)
        assertEquals(18, a.dartsThrown)
        assertEquals(501, a.scored)
        assertEquals(501 * 3.0 / 18, a.threeDartAverage, 1e-9)
        assertEquals(501 * 3.0 / 18, a.firstNineAverage, 1e-9)
        assertEquals(2, a.count180s)
        assertEquals(3, a.count140Plus)
        assertEquals(3, a.count100Plus)
        assertEquals(141, a.highestCheckout)
        assertEquals(1, a.checkouts)
        assertEquals(1, a.checkoutAttempts)
        assertEquals(100.0, a.checkoutPercent, 1e-9)
        assertEquals(1, a.doubleAttempts)
        assertEquals(1, a.doubleHits)
        assertEquals(100.0, a.doubleAccuracy, 1e-9)
        // Distribution: match 1 has 180, 180, 141; match 2 has three blank 3-dart visits.
        assertEquals(listOf(3, 0, 0, 0, 0, 0, 1, 0, 2), a.distribution)
        assertEquals(2, a.history.size)
        assertEquals(2, a.byMode.size)

        val b = career["B"]!!
        assertEquals(1, b.wins)
        assertEquals(1, b.matchesPlayed)
        assertEquals(301 * 3.0 / 7, b.threeDartAverage, 1e-9)
        assertEquals(50.0, b.checkoutPercent, 1e-9)
        assertEquals(1, b.count180s)
        assertEquals(0, b.bulls)
        val c = career["C"]!!
        assertEquals(0, c.wins)
        assertEquals(6, c.dartsThrown)
        assertEquals(0.0, c.threeDartAverage, 1e-9)
        assertEquals(0, c.checkoutAttempts)
    }

    @Test
    fun filtersSelectMatchesByModePlayerDateAndMatch() {
        val cfg501 = GameConfig(GameMode.X01_501, listOf("A", "C"), doubleOut = true)
        val cfg301 = GameConfig(GameMode.X01_301, listOf("A", "B"), doubleOut = true)
        val m1 = match(1, cfg501, listOf("T20", "T20", "T20", "MISS", "MISS", "MISS", "T20", "T20", "T20", "MISS", "MISS", "MISS", "T20", "T19", "D12"), 1_000_000L)
        val m2 = match(2, cfg301, listOf("MISS", "MISS", "MISS", "T20", "T20", "T20", "MISS", "MISS", "MISS", "T20", "S20", "S1", "MISS", "MISS", "MISS", "D20"), 2_000_000L)
        val matches = listOf(m1, m2)

        val only501 = StatsEngine.career(matches, StatsFilter(mode = GameMode.X01_501)).associateBy { it.name }
        assertEquals(setOf("A", "C"), only501.keys)
        assertEquals(1, only501["A"]!!.matchesPlayed)
        assertEquals(501 * 3.0 / 9, only501["A"]!!.threeDartAverage, 1e-9)

        val onlyB = StatsEngine.career(matches, StatsFilter(player = "B"))
        assertEquals(1, onlyB.size)
        assertEquals("B", onlyB[0].name)
        assertEquals(1, onlyB[0].wins)

        val byDate = StatsEngine.career(matches, StatsFilter(fromMs = 1_500_000L, toMs = 2_500_000L)).associateBy { it.name }
        assertEquals(setOf("A", "B"), byDate.keys)

        val onlyMatch2 = StatsEngine.career(matches, StatsFilter(matchId = 2)).associateBy { it.name }
        assertEquals(setOf("A", "B"), onlyMatch2.keys)

        val none = StatsEngine.career(matches, StatsFilter(mode = GameMode.CRICKET))
        assertTrue(none.isEmpty())

        val compare = StatsEngine.compare(matches, listOf("B", "A", "Nobody"))
        assertEquals(listOf("B", "A"), compare.map { it.name })
        assertEquals(100.0, compare[0].winRate, 1e-9)
        assertEquals(50.0, compare[1].winRate, 1e-9)

        val summaries = StatsEngine.summaries(matches)
        assertEquals(2, summaries.size)
        assertEquals("B", summaries[0].winnerName)
        assertEquals("A", summaries[1].winnerName)
        assertEquals(listOf("A", "B", "C"), StatsEngine.playerNames(matches))
    }

    @Test
    fun practiceAndCricketStatsAreTrackedSeparately() {
        val practise = match(3, GameConfig(GameMode.PRACTICE, listOf("Solo"), practiceDrill = PracticeDrill.DOUBLES, practiceTarget = "D20", practiceRounds = 1),
            listOf("D20", "S20", "D20"), 3_000_000L)
        val cricket = match(4, GameConfig(GameMode.CRICKET, listOf("Solo", "Other")), listOf("T20", "T20", "T20"), 4_000_000L)
        val career = StatsEngine.career(listOf(practise, cricket)).associateBy { it.name }
        val solo = career["Solo"]!!
        assertEquals(3, solo.practiceAttempts)
        assertEquals(2, solo.practiceHits)
        assertEquals(200.0 / 3.0, solo.practiceAccuracy, 1e-9)
        assertEquals(6, solo.dartsThrown)
        val cricketMode = solo.byMode.firstOrNull { it.mode == GameMode.CRICKET }
        assertNotNull(cricketMode)
        assertEquals(1, cricketMode!!.matches)
        assertTrue(solo.byMode.any { it.mode == GameMode.PRACTICE })
    }

    @Test
    fun unfinishedMatchesCountInAveragesButNotInWinRate() {
        val cfg = GameConfig(GameMode.X01_501, listOf("A", "B"), doubleOut = true)
        val inProgress = match(5, cfg, listOf("T20", "T20", "T20"), 5_000_000L, finished = false)
        val career = StatsEngine.career(listOf(inProgress)).associateBy { it.name }
        val a = career["A"]!!
        assertEquals(1, a.matchesPlayed)
        assertEquals(0, a.matchesFinished)
        assertEquals(0.0, a.winRate, 1e-9)
        assertEquals(180.0, a.threeDartAverage, 1e-9)
        assertEquals(1, a.count180s)
        assertEquals(1, a.history.size)
    }
}
