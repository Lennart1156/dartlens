package dev.dartlens.core.game

import dev.dartlens.core.geometry.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureV31Test {

    private fun t(s: String): DartThrow = DartThrow(Segment.fromLabel(s)!!, ThrowSource.MANUAL)
    private fun play(config: GameConfig, labels: List<String>): GameState = GameEngine.replay(config, labels.map { t(it) })

    // ---------- Shanghai ----------

    @Test
    fun shanghaiScoresOnlyTheRoundNumberAndCountsTheTotal() {
        val s = play(GameConfig(GameMode.SHANGHAI, listOf("A", "B")), listOf("T1", "S1", "T20", "D1", "T2", "S20"))
        // Round 1: A scores T1 (3) + S1 (1) + T20 (0, wrong number) = 4. B scores D1 (2) + T2 (0) + S20 (0) = 2.
        assertEquals(4, s.players[0].score)
        assertEquals(2, s.players[1].score)
        assertEquals(3, s.players[0].dartsThrown)
        assertEquals(3, s.players[1].dartsThrown)
        assertEquals(2, s.turnNumber)
        assertEquals("Round 2 \u00b7 hit 2", s.practiceTarget)
        assertEquals(0, s.currentPlayer)
    }

    @Test
    fun shanghaiWinsAtOnceWithSingleDoubleAndTriple() {
        val s = play(GameConfig(GameMode.SHANGHAI, listOf("A", "B")), listOf("MISS", "MISS", "MISS", "S1", "D1", "T1"))
        assertTrue(s.finished)
        assertEquals(1, s.winner)
        assertEquals("WIN", s.lastEvent)
        assertEquals(1 + 2 + 3, s.players[1].score)
        assertTrue(s.turns.last().finished)
    }

    @Test
    fun shanghaiEndsAfterRound20WithTheHighestScore() {
        val cfg = GameConfig(GameMode.SHANGHAI, listOf("A", "B"))
        val throws = ArrayList<String>()
        for (round in 1..20) {
            throws.add(if (round == 20) "S20" else "MISS"); throws.add("MISS"); throws.add("MISS")
            throws.add("T$round"); throws.add("S$round"); throws.add("MISS")
        }
        val s = play(cfg, throws)
        assertTrue(s.finished)
        assertEquals(1, s.winner)
        assertEquals(21, s.turnNumber)
        assertTrue(s.players[1].score > s.players[0].score)
        assertNull(s.practiceTarget)
    }

    // ---------- Checkout routes and table ----------

    @Test
    fun checkoutRoutesHonourTheRuleAndSumToTheScore() {
        for (rule in FinishRule.values()) {
            for (score in 2..170) {
                val routes = CheckoutCalculator.suggestRoutes(score, 3, rule, 0, 3)
                val single = CheckoutCalculator.suggest(score, 3, rule)
                if (single == null) {
                    assertTrue("no route for impossible score $score ($rule)", routes.isEmpty())
                } else {
                    assertTrue("missing route for $score ($rule)", routes.isNotEmpty())
                }
                for (r in routes) {
                    assertTrue(r.darts.size in 1..3)
                    assertEquals(score, r.darts.sumOf { it.score })
                    val last = r.darts.last()
                    when (rule) {
                        FinishRule.DOUBLE -> assertTrue("$rule finish for $score: ${r.label}", last.isDouble)
                        FinishRule.MASTER -> assertTrue("$rule finish for $score: ${r.label}", last.isDouble || last.multiplier == 3)
                        FinishRule.ANY -> assertFalse(last.isMiss)
                    }
                }
                assertEquals(routes.size, routes.map { it.label }.distinct().size)
            }
        }
    }

    @Test
    fun favouriteDoubleIsUsedFirstWhenItIsReachable() {
        val plain = CheckoutCalculator.suggestRoutes(80, 3, FinishRule.DOUBLE, 0, 3)
        assertEquals("T20 D10", plain.first().label)
        val fav = CheckoutCalculator.suggestRoutes(80, 3, FinishRule.DOUBLE, 16, 3)
        assertEquals("T16 D16", fav.first().label)
        assertTrue(fav.first().darts.last() == Segment.double(16))
        // Without a favourite, D16 is not part of the first route for 80.
        val withFav = CheckoutCalculator.suggestRoutes(100, 3, FinishRule.DOUBLE, 16, 3)
        assertTrue(withFav.isNotEmpty())
        assertEquals(16, withFav.first().darts.last().number)
        assertEquals("T20 D20", CheckoutCalculator.suggestRoutes(100, 3, FinishRule.DOUBLE, 0, 3).first().label)
    }

    @Test
    fun checkoutTableCoversEveryPossibleFinishAndHonoursTheFavourite() {
        val table = CheckoutCalculator.table(FinishRule.DOUBLE, 0)
        val byScore = table.toMap()
        for (bogey in listOf(169, 168, 166, 165, 163, 162, 159)) assertNull("$bogey is not a 3-dart finish", byScore[bogey])
        assertEquals(162, table.size)
        assertEquals("T20 T20 BULL", byScore[170]!!.label)
        assertEquals("D20", byScore[40]!!.label)
        for ((score, route) in table) {
            assertEquals(score, route.darts.sumOf { it.score })
            assertTrue(route.darts.last().isDouble)
            assertTrue(route.darts.size <= 3)
        }
        val favTable = CheckoutCalculator.table(FinishRule.DOUBLE, 16).toMap()
        assertEquals("D16", favTable[32]!!.label)
        assertEquals(FinishRule.DOUBLE, FinishRule.DOUBLE)
    }

    // ---------- Voice caller text ----------

    @Test
    fun callerPhrasesMatchRefereeWords() {
        assertEquals("one hundred and eighty", DartCaller.numberWords(180))
        assertEquals("one hundred", DartCaller.numberWords(100))
        assertEquals("one hundred and one", DartCaller.numberWords(101))
        assertEquals("fifty seven", DartCaller.numberWords(57))
        assertEquals("zero", DartCaller.numberWords(0))
        assertEquals("One hundred and eighty", DartCaller.forTurn(180, 3, bust = false, checkout = false))
        assertEquals("Sixty", DartCaller.forTurn(60, 3, bust = false, checkout = false))
        assertEquals("No score", DartCaller.forTurn(0, 3, bust = false, checkout = false))
        assertEquals("Bust", DartCaller.forTurn(20, 2, bust = true, checkout = false))
        assertEquals("Game shot", DartCaller.forTurn(40, 1, bust = false, checkout = true))
        assertEquals("Game shot and the leg", DartCaller.forTurn(40, 3, bust = false, checkout = true, legWon = true))
        assertEquals("Game shot and the set", DartCaller.forTurn(40, 3, bust = false, checkout = true, setWon = true))
        assertEquals("Game shot and the match", DartCaller.forTurn(40, 3, bust = false, checkout = true, legWon = true, matchWon = true))
        assertNull(DartCaller.forTurn(0, 0, bust = false, checkout = false))
    }

    // ---------- Doubles by target ----------

    @Test
    fun doubleTargetsAreCountedFromRecordedX01Turns() {
        // Match 1 (start 60, double out): A throws S20 then D20. Only D20 is a double attempt and it hits.
        val cfg1 = GameConfig(GameMode.X01_CUSTOM, listOf("A", "B"), doubleOut = true, startScore = 60)
        val m1Throws = listOf("S20", "D20")
        var state1 = play(cfg1, m1Throws)
        assertTrue(state1.finished)
        val m1 = RecordedMatch(1, cfg1, "X01_CUSTOM", m1Throws.map { RecordedThrow(Segment.fromLabel(it)!!) }, finished = true, createdAtMs = 1_000L)

        // Match 2 (start 50, double out): A throws S10 (bull attempt missed), D20 (D20 attempt hit).
        val cfg2 = GameConfig(GameMode.X01_CUSTOM, listOf("A", "B"), doubleOut = true, startScore = 50)
        val m2Throws = listOf("S10", "D20")
        val state2 = play(cfg2, m2Throws)
        assertTrue(state2.finished)
        val m2 = RecordedMatch(2, cfg2, "X01_CUSTOM", m2Throws.map { RecordedThrow(Segment.fromLabel(it)!!) }, finished = true, createdAtMs = 2_000L)

        val a = StatsEngine.career(listOf(m1, m2)).first { it.name == "A" }
        val byTarget = a.doubleTargets.associateBy { it.target }
        assertEquals(setOf(20, 25), byTarget.keys)
        assertEquals(2, byTarget[20]!!.attempts)
        assertEquals(2, byTarget[20]!!.hits)
        assertEquals(100.0, byTarget[20]!!.percent, 1e-9)
        assertEquals("D20", byTarget[20]!!.label)
        assertEquals(1, byTarget[25]!!.attempts)
        assertEquals(0, byTarget[25]!!.hits)
        assertEquals("Bull", byTarget[25]!!.label)
        // The per-target totals add up to the overall double counters.
        assertEquals(a.doubleAttempts, a.doubleTargets.sumOf { it.attempts })
        assertEquals(a.doubleHits, a.doubleTargets.sumOf { it.hits })
        assertEquals(3, a.doubleAttempts)
        assertEquals(2, a.doubleHits)
    }

    // ---------- Bot opponent ----------

    private fun botConfig(avg: Double, start: Int = 501, legs: Int = 1): GameConfig =
        GameConfig(GameMode.X01_CUSTOM, listOf("A", "DartBot"), doubleOut = true, startScore = start, legsToWin = legs, botPlayer = 1, botAverage = avg)

    @Test
    fun botConfigIsValidated() {
        var rejected = false
        try { GameConfig(GameMode.CRICKET, listOf("A", "Bot"), botPlayer = 1, botAverage = 60.0) } catch (e: IllegalArgumentException) { rejected = true }
        assertTrue("bot outside X01 must be rejected", rejected)
        rejected = false
        try { GameConfig(GameMode.X01_501, listOf("A", "Bot", "C"), botPlayer = 1, botAverage = 60.0) } catch (e: IllegalArgumentException) { rejected = true }
        assertTrue("bot must be the last player", rejected)
        rejected = false
        try { GameConfig(GameMode.X01_501, listOf("A", "Bot"), botPlayer = 1, botAverage = 10.0) } catch (e: IllegalArgumentException) { rejected = true }
        assertTrue("bot average below 20 must be rejected", rejected)
    }

    @Test
    fun botPlaysItsVisitAfterTheHumanTurnAndReturnsControl() {
        val cfg = botConfig(60.0)
        val s = play(cfg, listOf("MISS", "MISS", "MISS"))
        assertEquals("the human throws again after the bot visit", 0, s.currentPlayer)
        assertEquals(2, s.turns.size)
        assertEquals(6, s.dartsThrownTotal)
        assertTrue(s.turns.any { it.playerIndex == 1 && it.darts.size == 3 })
        assertTrue("bot must score something with a 60 average", s.players[1].score < 501)
        assertEquals(501, s.players[0].score)
    }

    @Test
    fun botGameIsDeterministicSoReplayAndUndoMatch() {
        val cfg = botConfig(70.0)
        val labels = listOf("MISS", "MISS", "MISS", "T20", "S20", "MISS")
        val a = play(cfg, labels)
        val b = play(cfg, labels)
        assertEquals(a, b)
        // Replaying the prefix and then the rest gives the same result as one replay (undo consistency).
        val prefix = GameEngine.replay(cfg, labels.take(3).map { t(it) })
        val rebuilt = labels.drop(3).fold(prefix) { st, l -> GameEngine.applyThrow(st, t(l)).first }
        assertEquals(a, rebuilt)
    }

    @Test
    fun botFinishesLegsAndItsAverageFollowsTheLevel() {
        fun simulate(avg: Double, maxHumanTurns: Int = 3000): GameState {
            // Nine legs give enough bot visits for a stable average.
            val cfg = botConfig(avg, legs = 9)
            var s = GameEngine.newGame(cfg)
            var guard = 0
            while (!s.finished && guard < maxHumanTurns) {
                guard++
                s = GameEngine.applyThrow(s, t("MISS")).first
                if (s.finished) break
                s = GameEngine.applyThrow(s, t("MISS")).first
                if (s.finished) break
                s = GameEngine.applyThrow(s, t("MISS")).first
            }
            return s
        }
        val low = simulate(50.0)
        val high = simulate(100.0)
        assertTrue("low bot must finish the match", low.finished)
        assertTrue("high bot must finish the match", high.finished)
        assertEquals("low bot wins because the human only misses", 1, low.winner)
        assertEquals(1, high.winner)
        assertEquals(9, low.players[1].legsWonTotal)
        assertEquals(9, high.players[1].legsWonTotal)

        fun botAverage(s: GameState): Double {
            val turns = s.turns.filter { it.playerIndex == 1 && !it.bust }
            val darts = s.turns.filter { it.playerIndex == 1 }.sumOf { it.darts.size }
            val scored = turns.sumOf { it.scored }
            return if (darts > 0) scored * 3.0 / darts else 0.0
        }
        val lowAvg = botAverage(low)
        val highAvg = botAverage(high)
        println("BOT_CALIBRATION low(50)=$lowAvg high(100)=$highAvg")
        assertTrue("bot 50 average should be 38..68 but was $lowAvg", lowAvg in 38.0..68.0)
        assertTrue("bot 100 average should be 82..118 but was $highAvg", highAvg in 82.0..118.0)
        assertTrue("bot 100 must score more than bot 50", highAvg > lowAvg + 15.0)
    }
}
