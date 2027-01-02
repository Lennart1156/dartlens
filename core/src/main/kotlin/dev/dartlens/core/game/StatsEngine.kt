package dev.dartlens.core.game

import dev.dartlens.core.geometry.Segment

/** One recorded throw as stored by the app (no Android types). */
data class RecordedThrow(
    val segment: Segment,
    val source: String = "SCANNER",
    val confidence: Double = 1.0,
    val boardXmm: Double = 0.0,
    val boardYmm: Double = 0.0,
    val timestampMs: Long = 0L,
    val originalLabel: String? = null,
    val autoAccepted: Boolean = true,
    val recovered: Boolean = false
)

/** One recorded match: the configuration and its throws in order. */
data class RecordedMatch(
    val id: Long,
    val config: GameConfig,
    val modeName: String,
    val throws: List<RecordedThrow>,
    val finished: Boolean,
    val createdAtMs: Long,
    val storedFinished: Boolean = finished
) {
    val isFinished: Boolean get() = finished || storedFinished
    val throwCount: Int get() = throws.size

    fun replay(): GameState = GameEngine.replay(
        config,
        throws.map { DartThrow(segment = it.segment, source = runCatching { ThrowSource.valueOf(it.source) }.getOrDefault(ThrowSource.MANUAL), confidence = it.confidence, boardXmm = it.boardXmm, boardYmm = it.boardYmm, timestampMs = it.timestampMs) }
    )
}

/** Filters for statistics. Only recorded matches are ever used. */
data class StatsFilter(
    val fromMs: Long? = null,
    val toMs: Long? = null,
    val mode: GameMode? = null,
    val player: String? = null,
    val matchId: Long? = null
)

data class PerformancePoint(
    val matchId: Long,
    val createdAtMs: Long,
    val mode: GameMode,
    val average: Double,
    val checkoutPercent: Double,
    val won: Boolean,
    val dartsThrown: Int,
    val scored: Int
)

data class ModeStats(
    val mode: GameMode,
    val matches: Int,
    val dartsThrown: Int,
    val scored: Int,
    val average: Double,
    val wins: Int,
    val checkouts: Int,
    val checkoutAttempts: Int
)

/** Double attempts and hits on one finishing target (1 to 20 = Dn, 25 = bull). */
data class DoubleTargetStat(val target: Int, val attempts: Int, val hits: Int) {
    val label: String get() = if (target == 25) "Bull" else "D$target"
    val percent: Double get() = if (attempts > 0) hits * 100.0 / attempts else 0.0
}

/** Darts hit on one segment label (for example "T20", "D20", "25", "BULL", "MISS") in recorded throws. */
data class SegmentHit(val label: String, val hits: Int)

data class CareerStats(
    val name: String,
    val matchesPlayed: Int,
    val matchesFinished: Int,
    val wins: Int,
    val winRate: Double,
    val legsWon: Int,
    val setsWon: Int,
    val dartsThrown: Int,
    val scored: Int,
    val threeDartAverage: Double,
    val firstNineAverage: Double,
    val checkoutAttempts: Int,
    val checkouts: Int,
    val checkoutPercent: Double,
    val highestCheckout: Int,
    val count180s: Int,
    val count140Plus: Int,
    val count100Plus: Int,
    val doubleAttempts: Int,
    val doubleHits: Int,
    val doubleAccuracy: Double,
    val distribution: List<Int>,
    val practiceHits: Int,
    val practiceAttempts: Int,
    val practiceAccuracy: Double,
    val bulls: Int,
    val history: List<PerformancePoint>,
    val byMode: List<ModeStats>,
    /** Per-target double record from X01 turns, for targets with at least one attempt. */
    val doubleTargets: List<DoubleTargetStat> = emptyList(),
    /** Fewest darts in a won X01 leg, or 0 when no leg was won. */
    val bestLegDarts: Int = 0,
    /** Dart counts by segment label from recorded turns, including a live unfinished visit. */
    val segments: List<SegmentHit> = emptyList()
)

data class MatchSummary(
    val matchId: Long,
    val mode: GameMode,
    val modeName: String,
    val createdAtMs: Long,
    val finished: Boolean,
    val winnerName: String?,
    val playerNames: List<String>,
    val throwCount: Int,
    val legsToWin: Int,
    val setsToWin: Int
)

/**
 * Career and match statistics computed by replaying recorded matches with the real game engine.
 * Nothing is estimated: every number comes from throws stored in the database.
 */
object StatsEngine {

    private class Acc(val name: String) {
        var matchesPlayed = 0
        var matchesFinished = 0
        var wins = 0
        var legsWon = 0
        var setsWon = 0
        var darts = 0
        var scored = 0
        var avgDarts = 0
        var avgScored = 0
        var fnPoints = 0
        var fnDarts = 0
        var ca = 0
        var co = 0
        var highestCheckout = 0
        var c100 = 0
        var c140 = 0
        var c180 = 0
        var da = 0
        var dh = 0
        val dist = IntArray(9)
        val dblAttempts = IntArray(26)
        val dblHits = IntArray(26)
        var practiceHits = 0
        var practiceAttempts = 0
        var bulls = 0
        var bestLegDarts = 0
        val segHits = HashMap<String, Int>()
        val history = ArrayList<PerformancePoint>()
        val byMode = LinkedHashMap<GameMode, ModeAcc>()
    }

    private class ModeAcc(val mode: GameMode) {
        var matches = 0
        var darts = 0
        var scored = 0
        var wins = 0
        var checkouts = 0
        var checkoutAttempts = 0
    }

    fun matchState(m: RecordedMatch): GameState = m.replay()

    fun summaries(matches: List<RecordedMatch>): List<MatchSummary> =
        matches.sortedByDescending { it.createdAtMs }.map { m ->
            val state = m.replay()
            MatchSummary(
                matchId = m.id, mode = m.config.mode, modeName = m.modeName, createdAtMs = m.createdAtMs,
                finished = m.isFinished || state.finished,
                winnerName = if (state.finished) state.winner?.let { state.players.getOrNull(it)?.name } else null,
                playerNames = m.config.playerNames, throwCount = m.throws.size,
                legsToWin = m.config.legsToWin, setsToWin = m.config.setsToWin
            )
        }

    fun playerNames(matches: List<RecordedMatch>): List<String> {
        val names = LinkedHashSet<String>()
        for (m in matches.sortedByDescending { it.createdAtMs }) for (p in m.config.playerNames) names.add(p)
        return names.toList()
    }

    /** Apply the date, mode, player and match filters. */
    fun filterMatches(matches: List<RecordedMatch>, filter: StatsFilter): List<RecordedMatch> = matches.filter { m ->
        if (filter.fromMs != null && m.createdAtMs < filter.fromMs) return@filter false
        if (filter.toMs != null && m.createdAtMs > filter.toMs) return@filter false
        if (filter.mode != null && m.config.mode != filter.mode) return@filter false
        if (filter.matchId != null && m.id != filter.matchId) return@filter false
        if (filter.player != null && !m.config.playerNames.contains(filter.player)) return@filter false
        if (m.throws.isEmpty() && !m.isFinished) return@filter false
        true
    }

    fun career(matches: List<RecordedMatch>, filter: StatsFilter = StatsFilter()): List<CareerStats> {
        val accs = LinkedHashMap<String, Acc>()
        for (m in filterMatches(matches, filter).sortedBy { it.createdAtMs }) {
            val state = m.replay()
            val perPlayer = MatchStats.compute(state)
            val bestLeg = MatchStats.bestLegDarts(state)
            val finished = m.isFinished || state.finished
            perPlayer.forEachIndexed { i, ps ->
                if (filter.player != null && ps.name != filter.player) return@forEachIndexed
                val a = accs.getOrPut(ps.name) { Acc(ps.name) }
                a.matchesPlayed++
                val legBest = bestLeg.getOrElse(i) { 0 }
                if (legBest > 0) a.bestLegDarts = if (a.bestLegDarts == 0) legBest else minOf(a.bestLegDarts, legBest)
                for (t in state.turns) if (t.playerIndex == i) for (d in t.darts) a.segHits[d.label] = (a.segHits[d.label] ?: 0) + 1
                if (!state.finished && state.currentPlayer == i) for (d in state.turnDarts) a.segHits[d.label] = (a.segHits[d.label] ?: 0) + 1
                if (finished) a.matchesFinished++
                val won = finished && state.winner == i
                if (won) a.wins++
                a.legsWon += ps.legsWon
                a.setsWon += ps.setsWon
                a.darts += ps.dartsThrown
                a.scored += ps.scored
                if (m.config.mode.isX01 || m.config.mode == GameMode.COUNT_UP) {
                    a.avgDarts += ps.dartsThrown
                    a.avgScored += ps.scored
                }
                a.fnPoints += ps.firstNinePoints
                a.fnDarts += ps.firstNineDarts
                a.ca += ps.checkoutAttempts
                a.co += ps.checkouts
                if (ps.highestCheckout > a.highestCheckout) a.highestCheckout = ps.highestCheckout
                a.c100 += ps.count100Plus
                a.c140 += ps.count140Plus
                a.c180 += ps.count180s
                a.da += ps.doubleAttempts
                a.dh += ps.doubleHits
                if (m.config.mode.isX01) {
                    for (t in state.turns) {
                        if (t.playerIndex != i) continue
                        var remaining = t.startScore
                        for (d in t.darts) {
                            if (remaining == 50 || (remaining in 2..40 && remaining % 2 == 0)) {
                                val target = if (remaining == 50) 25 else remaining / 2
                                a.dblAttempts[target]++
                                if (d.isDouble && d.score == remaining) a.dblHits[target]++
                            }
                            remaining -= d.score
                            if (remaining <= 0) break
                        }
                    }
                }
                for (k in 0 until 9) a.dist[k] += ps.distribution.getOrElse(k) { 0 }
                a.practiceHits += ps.practiceHits
                a.practiceAttempts += ps.practiceAttempts
                a.bulls += ps.bulls
                val ma = a.byMode.getOrPut(m.config.mode) { ModeAcc(m.config.mode) }
                ma.matches++
                ma.darts += ps.dartsThrown
                ma.scored += ps.scored
                if (won) ma.wins++
                ma.checkouts += ps.checkouts
                ma.checkoutAttempts += ps.checkoutAttempts
                if (m.config.mode.isX01 || m.config.mode == GameMode.COUNT_UP) {
                    a.history.add(
                        PerformancePoint(
                            matchId = m.id, createdAtMs = m.createdAtMs, mode = m.config.mode,
                            average = ps.average, checkoutPercent = ps.checkoutPercent, won = won,
                            dartsThrown = ps.dartsThrown, scored = ps.scored
                        )
                    )
                }
            }
        }
        return accs.values
            .sortedByDescending { it.matchesPlayed }
            .map { a ->
                val byMode = a.byMode.values.map { ma ->
                    ModeStats(
                        mode = ma.mode, matches = ma.matches, dartsThrown = ma.darts, scored = ma.scored,
                        average = if (ma.mode.isX01 && ma.darts > 0) ma.scored * 3.0 / ma.darts else 0.0,
                        wins = ma.wins, checkouts = ma.checkouts, checkoutAttempts = ma.checkoutAttempts
                    )
                }
                CareerStats(
                    name = a.name, matchesPlayed = a.matchesPlayed, matchesFinished = a.matchesFinished,
                    wins = a.wins, winRate = if (a.matchesFinished > 0) a.wins * 100.0 / a.matchesFinished else 0.0,
                    legsWon = a.legsWon, setsWon = a.setsWon, dartsThrown = a.darts, scored = a.scored,
                    threeDartAverage = if (a.avgDarts > 0) a.avgScored * 3.0 / a.avgDarts else 0.0,
                    firstNineAverage = if (a.fnDarts > 0) a.fnPoints * 3.0 / a.fnDarts else 0.0,
                    checkoutAttempts = a.ca, checkouts = a.co,
                    checkoutPercent = if (a.ca > 0) a.co * 100.0 / a.ca else 0.0,
                    highestCheckout = a.highestCheckout, count180s = a.c180, count140Plus = a.c140, count100Plus = a.c100,
                    doubleAttempts = a.da, doubleHits = a.dh,
                    doubleAccuracy = if (a.da > 0) a.dh * 100.0 / a.da else 0.0,
                    distribution = a.dist.toList(), practiceHits = a.practiceHits, practiceAttempts = a.practiceAttempts,
                    practiceAccuracy = if (a.practiceAttempts > 0) a.practiceHits * 100.0 / a.practiceAttempts else 0.0,
                    bulls = a.bulls, history = a.history, byMode = byMode,
                    doubleTargets = ((1..20) + 25).filter { a.dblAttempts[it] > 0 }
                        .map { DoubleTargetStat(it, a.dblAttempts[it], a.dblHits[it]) },
                    bestLegDarts = a.bestLegDarts,
                    segments = a.segHits.toSortedMap().map { (label, hits) -> SegmentHit(label, hits) }
                )
            }
    }

    /** Compare specific players in the given order (missing players are omitted). */
    fun compare(matches: List<RecordedMatch>, names: List<String>, filter: StatsFilter = StatsFilter()): List<CareerStats> {
        val all = career(matches, filter.copy(player = null)).associateBy { it.name }
        return names.mapNotNull { all[it] }
    }
}
