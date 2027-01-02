package dev.dartlens.core.game

import dev.dartlens.core.geometry.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameModesV3Test {

    private fun t(s: String): DartThrow = DartThrow(Segment.fromLabel(s)!!, ThrowSource.MANUAL)
    private fun play(config: GameConfig, labels: List<String>): GameState = GameEngine.replay(config, labels.map { t(it) })

    // ---------- X01 variants ----------

    @Test
    fun x01_701_and_1001_start_fromTheirScores() {
        val s701 = GameEngine.newGame(GameConfig(GameMode.X01_701, listOf("A", "B")))
        assertEquals(701, s701.players[0].score)
        val s1001 = play(GameConfig(GameMode.X01_1001, listOf("A", "B"), doubleOut = false), listOf("T20", "T20", "T20"))
        assertEquals(1001 - 180, s1001.players[0].score)
        assertFalse(s1001.finished)
    }

    @Test
    fun custom_start_scoreIsUsedAndValidated() {
        val cfg = GameConfig(GameMode.X01_CUSTOM, listOf("A"), doubleOut = true, startScore = 40)
        assertEquals(40, cfg.startingScore)
        val s = play(cfg, listOf("D20"))
        assertTrue(s.finished)
        assertEquals(0, s.winner)
        assertEquals("CHECKOUT", s.lastEvent)
        var rejected = false
        try { GameConfig(GameMode.X01_CUSTOM, listOf("A"), startScore = 1) } catch (e: IllegalArgumentException) { rejected = true }
        assertTrue("start score below 2 must be rejected", rejected)
        rejected = false
        try { GameConfig(GameMode.X01_501, listOf("A"), doubleOut = true, masterOut = true) } catch (e: IllegalArgumentException) { rejected = true }
        assertTrue("double out and master out together must be rejected", rejected)
    }

    @Test
    fun doubleInScoresOnlyAfterADoubleAndABustVoidsTheEntry() {
        val cfg = GameConfig(GameMode.X01_CUSTOM, listOf("A", "B"), doubleOut = true, doubleIn = true, startScore = 101)
        // Three singles do not open the score.
        var s = play(cfg, listOf("T20", "S20", "S20"))
        assertEquals("darts before the first double score nothing", 101, s.players[0].score)
        assertEquals(1, s.currentPlayer)
        assertEquals(false, s.players[0].opened)
        // B misses, A enters with D20 (61) and T20 leaves 1 -> bust: score and entry reset.
        s = play(cfg, listOf("T20", "S20", "S20", "MISS", "MISS", "MISS", "D20", "T20"))
        assertEquals("bust restores the score at the start of the visit", 101, s.players[0].score)
        assertFalse("the next visit must enter with a double again", s.players[0].opened)
        assertTrue(s.turns.any { it.bust && it.darts.map { d -> d.label } == listOf("D20", "T20") })
        // Enter properly: D20 (61), S20 (41), S1 (40); B misses; D20 checks out.
        s = play(cfg, listOf(
            "T20", "S20", "S20",
            "MISS", "MISS", "MISS",
            "D20", "T20",
            "MISS", "MISS", "MISS",
            "D20", "S20", "S1",
            "MISS", "MISS", "MISS",
            "D20"
        ))
        assertEquals(0, s.players[0].score)
        assertTrue(s.finished)
        assertEquals(0, s.winner)
    }

    @Test
    fun masterOutFinishesOnADoubleOrTripleOnly() {
        val cfg = GameConfig(GameMode.X01_CUSTOM, listOf("A", "B"), doubleOut = false, masterOut = true, startScore = 60)
        // Three singles reach zero but do not finish: bust.
        var s = play(cfg, listOf("S20", "S20", "S20"))
        assertEquals(60, s.players[0].score)
        assertTrue(s.turns[0].bust)
        assertTrue(s.finished == false)
        // T20 finishes.
        s = play(cfg, listOf("T20"))
        assertTrue(s.finished)
        assertEquals("CHECKOUT", s.lastEvent)
        // Leaving 1 is not a bust in master out; the next dart that reaches zero with a single is a bust.
        val cfg2 = GameConfig(GameMode.X01_CUSTOM, listOf("A", "B"), doubleOut = false, masterOut = true, startScore = 61)
        val s2 = play(cfg2, listOf("T20", "S1"))
        assertEquals(61, s2.players[0].score)
        assertEquals(1, s2.currentPlayer)
        // Double and bull finishes also work.
        assertTrue(play(GameConfig(GameMode.X01_CUSTOM, listOf("A"), doubleOut = false, masterOut = true, startScore = 40), listOf("D20")).finished)
        assertTrue(play(GameConfig(GameMode.X01_CUSTOM, listOf("A"), doubleOut = false, masterOut = true, startScore = 50), listOf("BULL")).finished)
    }

    @Test
    fun checkoutCalculatorSupportsMasterOut() {
        assertEquals("T20", CheckoutCalculator.suggest(60, 3, FinishRule.MASTER)!!.label)
        assertEquals("T19", CheckoutCalculator.suggest(57, 3, FinishRule.MASTER)!!.label)
        assertEquals("BULL", CheckoutCalculator.suggest(50, 3, FinishRule.MASTER)!!.label)
        assertEquals("T20 T20 BULL", CheckoutCalculator.suggest(170, 3, FinishRule.MASTER)!!.label)
        assertNull(CheckoutCalculator.suggest(1, 3, FinishRule.MASTER))
        // Brute force: master out = double, triple or inner bull as the last dart.
        val all = ArrayList<Segment>()
        for (n in 1..20) { all.add(Segment.single(n)); all.add(Segment.double(n)); all.add(Segment.triple(n)) }
        all.add(Segment.OUTER_BULL); all.add(Segment.INNER_BULL); all.add(Segment.MISS)
        val finishes = HashSet<Int>()
        for (a in all) for (b in all) for (c in all) {
            if (!(c.isDouble || c.multiplier == 3)) continue
            val sum = a.score + b.score + c.score
            if (sum in 1..170) finishes.add(sum)
        }
        for (score in 2..170) {
            val route = CheckoutCalculator.suggest(score, 3, FinishRule.MASTER)
            if (score in finishes) {
                assertNotNull("master-out finish for $score", route)
                assertEquals(score, route!!.darts.sumOf { it.score })
                val last = route.darts.last()
                assertTrue("master-out route for $score ends on double or triple", last.isDouble || last.multiplier == 3)
                assertTrue(route.darts.size <= 3)
            } else {
                assertNull("no master-out finish for $score", route)
            }
        }
    }

    @Test
    fun legsAndSetsResetTheScoreAndTheLegWinnerStartsFirst() {
        // Two legs to win the match.
        val cfg = GameConfig(GameMode.X01_CUSTOM, listOf("A", "B"), doubleOut = true, startScore = 40, legsToWin = 2)
        var s = play(cfg, listOf("D20"))
        assertFalse(s.finished)
        assertEquals("LEG", s.lastEvent)
        assertEquals(1, s.players[0].legs)
        assertEquals(1, s.players[0].legsWonTotal)
        assertEquals(2, s.legNumber)
        assertEquals("winner of the leg throws first", 0, s.currentPlayer)
        assertEquals("scores reset for the new leg", 40, s.players[0].score)
        assertEquals(40, s.players[1].score)
        assertTrue(s.turns.last().checkout)
        s = play(cfg, listOf("D20", "D20"))
        assertTrue(s.finished)
        assertEquals(0, s.winner)
        assertEquals(2, s.players[0].legs)
        assertEquals(2, s.players[0].legsWonTotal)
        assertEquals("CHECKOUT", s.lastEvent)
        // A leg win by the second player also resets the first player's score.
        val s2 = play(cfg, listOf("MISS", "MISS", "MISS", "D20"))
        assertEquals(1, s2.players[1].legs)
        assertEquals(1, s2.currentPlayer)
        assertEquals(40, s2.players[0].score)

        // Sets: first to two sets with one leg each.
        val setCfg = GameConfig(GameMode.X01_CUSTOM, listOf("A", "B"), doubleOut = true, startScore = 40, legsToWin = 1, setsToWin = 2)
        var ss = play(setCfg, listOf("D20"))
        assertFalse(ss.finished)
        assertEquals("SET", ss.lastEvent)
        assertEquals(1, ss.players[0].sets)
        assertEquals(0, ss.players[0].legs)
        assertEquals(2, ss.setNumber)
        assertEquals(40, ss.players[0].score)
        assertEquals(40, ss.players[1].score)
        ss = play(setCfg, listOf("D20", "D20"))
        assertTrue(ss.finished)
        assertEquals(0, ss.winner)
        assertEquals(2, ss.players[0].sets)
        assertEquals(2, ss.players[0].setsWonTotal)
        assertEquals(2, ss.players[0].legsWonTotal)
    }

    // ---------- Practice ----------

    @Test
    fun practiceAroundTheClockCountsHitsAndFinishesAfterTheCycle() {
        val cfg = GameConfig(GameMode.PRACTICE, listOf("Solo"), practiceDrill = PracticeDrill.AROUND_THE_CLOCK, atcIncludeBull = false, practiceRounds = 1)
        val s0 = play(cfg, listOf("S2", "S1"))
        assertEquals(1, s0.players[0].practiceHits)
        assertEquals(2, s0.players[0].practiceAttempts)
        assertEquals("S2", s0.practiceTarget)
        val s = play(cfg, (1..20).map { "S$it" })
        assertTrue(s.finished)
        assertEquals(0, s.winner)
        assertEquals(20, s.players[0].practiceHits)
        assertEquals(20, s.players[0].practiceAttempts)
        assertNull(s.practiceTarget)
    }

    @Test
    fun practiceDoublesTriplesAndBullseyeTrackAccuracy() {
        val d = GameConfig(GameMode.PRACTICE, listOf("Solo"), practiceDrill = PracticeDrill.DOUBLES, practiceTarget = "D20", practiceRounds = 1)
        var s = play(d, listOf("D20", "S20", "D20"))
        assertTrue(s.finished)
        assertEquals(2, s.players[0].practiceHits)
        assertEquals(3, s.players[0].practiceAttempts)
        assertEquals(80, s.players[0].score)
        var s1 = GameEngine.newGame(d)
        assertEquals("D20", s1.practiceTarget)
        s1 = play(d, listOf("T20", "D20"))
        assertEquals(1, s1.players[0].practiceHits)

        val tr = GameConfig(GameMode.PRACTICE, listOf("Solo"), practiceDrill = PracticeDrill.TRIPLES, practiceTarget = "T20", practiceRounds = 1)
        val st = play(tr, listOf("T20", "T20", "S20"))
        assertTrue(st.finished)
        assertEquals(2, st.players[0].practiceHits)
        assertEquals(120, st.players[0].score)

        val bull = GameConfig(GameMode.PRACTICE, listOf("Solo"), practiceDrill = PracticeDrill.BULLSEYE, practiceRounds = 1)
        val sb = play(bull, listOf("BULL", "25", "S20"))
        assertTrue(sb.finished)
        assertEquals(2, sb.players[0].practiceHits)
        assertEquals(75, sb.players[0].score)
    }

    @Test
    fun practiceRandomTargetIsDeterministicForTheSameSeed() {
        val cfg = GameConfig(GameMode.PRACTICE, listOf("Solo"), practiceDrill = PracticeDrill.RANDOM_TARGET, practiceRounds = 2, practiceSeed = 77)
        val s0 = GameEngine.newGame(cfg)
        val first = s0.practiceTarget
        assertNotNull(first)
        assertEquals(GameEngine.randomPracticeTarget(77, 0).label, first)
        assertEquals(GameEngine.randomPracticeTarget(77, 1).label, s0.copy(players = s0.players.map { it.copy(practiceAttempts = 1) }).let { GameEngine.practiceTargetFor(cfg, it.players[0])!!.label })
        // Hit the first target, then miss; the next target follows the deterministic sequence.
        val s1 = play(cfg, listOf(first!!, "MISS", "MISS", "MISS", "MISS", "MISS"))
        assertTrue(s1.finished)
        assertEquals(1, s1.players[0].practiceHits)
        assertEquals(6, s1.players[0].practiceAttempts)
        // Same throws with the same seed give the same result.
        val s2 = play(cfg, listOf(first, "MISS", "MISS", "MISS", "MISS", "MISS"))
        assertEquals(s1, s2)
    }

    @Test
    fun checkoutPracticeAcceptsOnlyADoubleFinishAndAdvancesThroughTheSequence() {
        val cfg = GameConfig(GameMode.CHECKOUT_PRACTICE, listOf("Solo"), practiceRounds = 2)
        val s0 = GameEngine.newGame(cfg)
        assertEquals(170, s0.players[0].score)
        assertEquals("Checkout 170", s0.practiceTarget)
        // 170: T20 T20 BULL -> checkout.
        val s1 = play(cfg, listOf("T20", "T20", "BULL"))
        assertEquals(1, s1.players[0].practiceHits)
        assertEquals(1, s1.players[0].practiceAttempts)
        assertEquals(167, s1.players[0].score)
        assertEquals("Checkout 167", s1.practiceTarget)
        assertFalse(s1.finished)
        // 167: T20 T19 BULL -> checkout and finish.
        val s2 = play(cfg, listOf("T20", "T20", "BULL", "T20", "T19", "BULL"))
        assertTrue(s2.finished)
        assertEquals(0, s2.winner)
        assertEquals(2, s2.players[0].practiceHits)
        assertEquals(2, s2.players[0].practiceAttempts)
        // Missing three darts is an attempt without a hit; finishing on a single is not a checkout.
        val s3 = play(cfg, listOf("MISS", "MISS", "MISS", "T20", "T20", "S10"))
        assertEquals(0, s3.players[0].practiceHits)
        assertEquals(2, s3.players[0].practiceAttempts)
        assertTrue(s3.finished)
    }

    // ---------- Bob's 27 ----------

    @Test
    fun bobs27ScoresDoublesAndLoses27ForABlankVisit() {
        val cfg = GameConfig(GameMode.BOBS_27, listOf("Solo"), bobIncludesBull = false)
        val s0 = GameEngine.newGame(cfg)
        assertEquals(27, s0.players[0].score)
        assertEquals("D1", s0.practiceTarget)
        // Round 1 (D1): three D1 = 6 points -> 33.
        var s = play(cfg, listOf("D1", "D1", "D1"))
        assertEquals(33, s.players[0].score)
        assertEquals(2, s.turnNumber)
        assertEquals("D2", s.practiceTarget)
        // Round 2 (D2): no D2 hit -> -27 -> 6.
        s = play(cfg, listOf("D1", "D1", "D1", "S2", "D1", "MISS"))
        assertEquals(6, s.players[0].score)
        assertEquals(3, s.turnNumber)
        // Round 3 (D3): D3 twice = 12 -> 18.
        s = play(cfg, listOf("D1", "D1", "D1", "S2", "D1", "MISS", "D3", "D3", "MISS"))
        assertEquals(18, s.players[0].score)
        assertFalse(s.finished)
    }

    @Test
    fun bobs27EndsWhenTheScoreFallsBelowZero() {
        val cfg = GameConfig(GameMode.BOBS_27, listOf("Solo"), bobIncludesBull = false)
        // Round 1 blank: 27 -> 0. Round 2 blank: 0 -> below zero -> eliminated, game finished.
        var s = play(cfg, listOf("MISS", "MISS", "MISS"))
        assertEquals(0, s.players[0].score)
        assertFalse(s.players[0].eliminated)
        s = play(cfg, listOf("MISS", "MISS", "MISS", "MISS", "MISS", "MISS"))
        assertEquals(0, s.players[0].score)
        assertTrue(s.players[0].eliminated)
        assertTrue(s.finished)
        assertEquals(0, s.winner)
    }

    @Test
    fun bobs27PlaysEveryRoundThroughBullForTwoPlayers() {
        val cfg = GameConfig(GameMode.BOBS_27, listOf("A", "B"), bobIncludesBull = true)
        val labels = ArrayList<String>()
        // Round 1 (D1): A scores 6, B scores 0 (-27 -> 0).
        labels += listOf("D1", "D1", "D1", "MISS", "MISS", "MISS")
        val s1 = play(cfg, labels)
        assertEquals(33, s1.players[0].score)
        assertEquals(0, s1.players[1].score)
        assertEquals(2, s1.turnNumber)
        assertEquals(0, s1.currentPlayer)
        // Play all 21 rounds (D1..D20 + bull) without another score: A gets eliminated on round 2; B is already on 0.
        labels.clear()
        labels += listOf("D1", "D1", "D1", "MISS", "MISS", "MISS")
        val s2 = play(cfg, labels)
        assertEquals(2, s2.turnNumber)
        assertEquals(0, s2.currentPlayer)
        // Finish by scoring every remaining double: rounds 2..20 with D(n)x1 and bull.
        labels.clear()
        labels += listOf("D1", "D1", "D1")           // A round 1 (A = 33)
        labels += listOf("MISS", "MISS", "MISS")     // B round 1 (B = 0)
        for (n in 2..20) {
            labels += listOf("D$n", "MISS", "MISS")   // A
            labels += listOf("D$n", "MISS", "MISS")   // B
        }
        labels += listOf("BULL", "MISS", "MISS")     // A round 21
        labels += listOf("BULL", "MISS", "MISS")     // B round 21
        val s3 = play(cfg, labels)
        assertTrue(s3.finished)
        // A: 6 + sum(2*n, n=2..20) + 50; B: same. Both equal.
        val rest = (2..20).sumOf { 2 * it } + 50
        assertEquals(33 + rest, s3.players[0].score)
        assertEquals(0 + rest, s3.players[1].score)
        assertEquals(21, s3.turns.count { it.playerIndex == 0 })
        assertEquals(21, s3.turns.count { it.playerIndex == 1 })
    }
}
