package dev.dartlens.core.game

import dev.dartlens.core.geometry.BoardDimensions
import dev.dartlens.core.geometry.Segment

enum class GameMode(val displayName: String, val description: String) {
    X01_501("501", "501, double out"),
    X01_301("301", "301"),
    X01_701("701", "701"),
    X01_1001("1001", "1001"),
    X01_CUSTOM("Custom X01", "X01 with your own starting score"),
    CRICKET("Cricket", "Close 20-15 and bull, then score the most points"),
    COUNT_UP("Count Up", "Fixed number of rounds, highest total wins"),
    AROUND_THE_CLOCK("Around the Clock", "Hit 1 to 20 in order, bull last"),
    PRACTICE("Practice", "Target drills with hits and accuracy"),
    CHECKOUT_PRACTICE("Checkout Practice", "Check out 3-dart finishes"),
    BOBS_27("Bob's 27", "Start on 27, hit each double, lose 27 for a blank visit"),
    SHANGHAI("Shanghai", "Hit singles, doubles and triples of 1 to 20; a Shanghai wins at once");

    val isX01: Boolean
        get() = this == X01_501 || this == X01_301 || this == X01_701 || this == X01_1001 || this == X01_CUSTOM
    val isPractice: Boolean get() = this == PRACTICE || this == CHECKOUT_PRACTICE
    val startScore: Int
        get() = when (this) {
            X01_501 -> 501
            X01_301 -> 301
            X01_701 -> 701
            X01_1001 -> 1001
            else -> 0
        }
}

/** Rule for the dart that finishes an X01 leg. */
enum class FinishRule { ANY, DOUBLE, MASTER }

/** Practice drills for [GameMode.PRACTICE]. */
enum class PracticeDrill(val title: String, val description: String) {
    AROUND_THE_CLOCK("Around the Clock", "Hit 1 to 20 in order, bull last"),
    DOUBLES("Target doubles", "Hit one chosen double on every dart"),
    TRIPLES("Target triples", "Hit one chosen triple on every dart"),
    BULLSEYE("Bullseye", "Hit the bull as often as you can"),
    RANDOM_TARGET("Random target", "A new random target on every dart");

    companion object {
        fun parse(raw: String?): PracticeDrill =
            values().firstOrNull { it.name == raw?.trim()?.uppercase() } ?: AROUND_THE_CLOCK
    }
}

data class GameConfig(
    val mode: GameMode,
    val playerNames: List<String>,
    val doubleOut: Boolean = true,
    val countUpRounds: Int = 8,
    val atcIncludeBull: Boolean = true,
    /** Starting score for [GameMode.X01_CUSTOM]. */
    val startScore: Int = 0,
    val doubleIn: Boolean = false,
    val masterOut: Boolean = false,
    /** Legs needed to win a match (or a set when [setsToWin] is greater than 1). */
    val legsToWin: Int = 1,
    val setsToWin: Int = 1,
    val practiceDrill: PracticeDrill = PracticeDrill.AROUND_THE_CLOCK,
    /** Target segment for doubles/triples drills, for example "D20" or "T20". */
    val practiceTarget: String = "",
    /** Around the Clock: full cycles. Doubles/Triples/Bullseye/Random: visits of 3 darts. Checkout practice: attempts. */
    val practiceRounds: Int = 5,
    val practiceSeed: Int = 1,
    val bobIncludesBull: Boolean = true,
    /** Index of the bot player (X01 only) or -1 for a normal game. The bot must be the last player. */
    val botPlayer: Int = -1,
    /** Bot skill as a 3-dart average (20 to 130). Only used when [botPlayer] is set. */
    val botAverage: Double = 0.0
) {
    init {
        require(playerNames.size in 1..4) { "A game needs 1 to 4 players" }
        require(botPlayer == -1 || botPlayer == playerNames.lastIndex) { "The bot must be the last player" }
        if (botPlayer >= 0) {
            require(mode.isX01) { "A bot opponent is available in X01 games only" }
            require(botAverage in 20.0..130.0) { "Bot average must be between 20 and 130" }
        }
        require(countUpRounds in 1..50) { "Rounds must be between 1 and 50" }
        require(legsToWin in 1..9) { "Legs must be between 1 and 9" }
        require(setsToWin in 1..9) { "Sets must be between 1 and 9" }
        require(practiceRounds in 1..50) { "Practice rounds must be between 1 and 50" }
        require(!(doubleOut && masterOut)) { "Choose double out or master out, not both" }
        if (mode == GameMode.X01_CUSTOM) require(startScore in 2..2000) { "Custom start score must be between 2 and 2000" }
    }

    val startingScore: Int
        get() = when {
            mode == GameMode.X01_CUSTOM -> startScore
            mode.isX01 -> mode.startScore
            else -> 0
        }
    val totalDartsPerPlayer: Int? get() = if (mode == GameMode.COUNT_UP) countUpRounds * 3 else null
    val atcTargets: List<Int> get() = if (atcIncludeBull) (1..20).toList() + 25 else (1..20).toList()
    val outRule: FinishRule
        get() = when {
            masterOut -> FinishRule.MASTER
            doubleOut -> FinishRule.DOUBLE
            else -> FinishRule.ANY
        }

    /** Segment for a doubles/triples practice drill. Bull doubles count as the inner bull. */
    fun practiceTargetSegment(): Segment? {
        val parsed = practiceTarget.trim().takeIf { it.isNotEmpty() }?.let { Segment.fromLabel(it) }
        return when (practiceDrill) {
            PracticeDrill.DOUBLES -> {
                val n = parsed?.number?.takeIf { it in 1..20 } ?: 20
                Segment.double(n)
            }
            PracticeDrill.TRIPLES -> {
                val n = parsed?.number?.takeIf { it in 1..20 } ?: 20
                Segment.triple(n)
            }
            PracticeDrill.BULLSEYE -> Segment.INNER_BULL
            PracticeDrill.AROUND_THE_CLOCK -> {
                val t = atcTargets
                if (t.isEmpty()) Segment.single(1) else {
                    val n = t.first()
                    if (n == 25) Segment.INNER_BULL else Segment.single(n)
                }
            }
            PracticeDrill.RANDOM_TARGET -> null
        }
    }
}

enum class ThrowSource { SCANNER, MANUAL, CORRECTED }

data class DartThrow(
    val segment: Segment,
    val source: ThrowSource = ThrowSource.MANUAL,
    val playerIndex: Int = -1,
    val confidence: Double? = null,
    val detectionId: Long? = null,
    val boardXmm: Double? = null,
    val boardYmm: Double? = null,
    val imageX: Double? = null,
    val imageY: Double? = null,
    val timestampMs: Long = 0L
)

data class PlayerGameState(
    val name: String,
    /** X01: remaining score. Count Up: running total. Checkout practice: remaining score of the current checkout. Bob's 27: card score. */
    val score: Int = 0,
    /** Cricket marks 0..3 for targets [20, 19, 18, 17, 16, 15, 25]. */
    val marks: List<Int> = List(7) { 0 },
    /** Cricket points. */
    val points: Int = 0,
    /** Around the Clock: number of targets completed (index into [GameConfig.atcTargets]). */
    val atcProgress: Int = 0,
    val dartsThrown: Int = 0,
    /** X01 with double-in: true once the player has entered the leg. Always true otherwise. */
    val opened: Boolean = true,
    /** Legs in the current set. */
    val legs: Int = 0,
    /** Sets in the current match. */
    val sets: Int = 0,
    /** Legs won in the whole match (never reset when a set ends). */
    val legsWonTotal: Int = 0,
    val setsWonTotal: Int = 0,
    val practiceHits: Int = 0,
    /** Darts thrown in the current practice drill (Checkout practice: completed attempts). */
    val practiceAttempts: Int = 0,
    /** Around the Clock: target index in the current cycle. */
    val practiceTargetIndex: Int = 0,
    /** Around the Clock: completed cycles. */
    val practiceCycles: Int = 0,
    /** Bob's 27: true once the card score fell below zero. */
    val eliminated: Boolean = false
)

data class TurnRecord(
    val turnNumber: Int,
    val playerIndex: Int,
    val darts: List<Segment>,
    val startScore: Int,
    val endScore: Int,
    /** Effective points added to the player's score this turn (0 for a bust turn in X01). */
    val scored: Int,
    val bust: Boolean,
    val checkout: Boolean,
    val finished: Boolean,
    val legNumber: Int = 1
)

data class GameState(
    val config: GameConfig,
    val players: List<PlayerGameState>,
    val currentPlayer: Int,
    val turnDart: Int,
    val turnStartScore: Int,
    val turnDarts: List<Segment>,
    val turns: List<TurnRecord>,
    val winner: Int?,
    val finished: Boolean,
    val turnNumber: Int,
    val dartsThrownTotal: Int,
    val lastEvent: String?,
    val legNumber: Int = 1,
    val setNumber: Int = 1,
    /** Practice modes: label of the target for the next dart of the current player. */
    val practiceTarget: String? = null,
    /** Practice modes: maximum attempts (or targets hit for Around the Clock). */
    val practiceGoal: Int = 0,
    /** Double-in state of the current player at the start of the current visit. */
    val turnStartOpened: Boolean = true
) {
    val current: PlayerGameState get() = players[currentPlayer]
    val dartsLeftInTurn: Int get() = 3 - turnDart

    /** Cricket marks remaining on target index 0..6. */
    fun marksOn(playerIndex: Int, targetIndex: Int): Int = players[playerIndex].marks[targetIndex]
}

data class ThrowOutcome(
    val accepted: Boolean,
    val bust: Boolean = false,
    val checkout: Boolean = false,
    val gameFinished: Boolean = false,
    val turnEnded: Boolean = false,
    val message: String? = null
)

object GameEngine {

    /** Fixed checkout scores for Checkout Practice, hardest first. */
    val CHECKOUT_SEQUENCE = intArrayOf(170, 167, 164, 161, 160, 158, 150, 141, 136, 121, 100, 81, 64, 50, 40, 32, 24, 16, 8, 2)

    private val RANDOM_TARGETS: List<Segment> = buildList {
        for (n in 1..20) {
            add(Segment.single(n)); add(Segment.double(n)); add(Segment.triple(n))
        }
        add(Segment.OUTER_BULL)
        add(Segment.INNER_BULL)
    }

    /** Deterministic pseudo-random target (same for the same seed and attempt on every device). */
    fun randomPracticeTarget(seed: Int, attempt: Int): Segment {
        var x = seed.toLong() * -7046029254386353131L + (attempt + 1).toLong() * -4417276706812531889L
        x = x xor (x ushr 33)
        x *= -49064778989728563L
        x = x xor (x ushr 33)
        x *= -4265267296055464877L
        x = x xor (x ushr 33)
        val raw = (x ushr 1) % RANDOM_TARGETS.size
        val idx = (if (raw < 0) raw + RANDOM_TARGETS.size else raw).toInt()
        return RANDOM_TARGETS[idx]
    }

    fun practiceTargetFor(config: GameConfig, player: PlayerGameState): Segment? = when (config.practiceDrill) {
        PracticeDrill.AROUND_THE_CLOCK -> {
            val t = config.atcTargets
            if (t.isEmpty()) Segment.single(1) else {
                val n = t[player.practiceTargetIndex.coerceIn(0, t.size - 1)]
                if (n == 25) Segment.INNER_BULL else Segment.single(n)
            }
        }
        PracticeDrill.DOUBLES -> config.practiceTargetSegment() ?: Segment.double(20)
        PracticeDrill.TRIPLES -> config.practiceTargetSegment() ?: Segment.triple(20)
        PracticeDrill.BULLSEYE -> Segment.INNER_BULL
        PracticeDrill.RANDOM_TARGET -> randomPracticeTarget(config.practiceSeed, player.practiceAttempts)
    }

    fun practiceGoal(config: GameConfig): Int = when (config.mode) {
        GameMode.PRACTICE -> if (config.practiceDrill == PracticeDrill.AROUND_THE_CLOCK) config.practiceRounds * config.atcTargets.size else config.practiceRounds * 3
        GameMode.CHECKOUT_PRACTICE -> config.practiceRounds
        GameMode.BOBS_27 -> if (config.bobIncludesBull) 21 else 20
        else -> 0
    }

    private fun practiceDone(config: GameConfig, p: PlayerGameState): Boolean =
        if (config.practiceDrill == PracticeDrill.AROUND_THE_CLOCK) p.practiceCycles >= config.practiceRounds
        else p.practiceAttempts >= config.practiceRounds * 3

    fun newGame(config: GameConfig): GameState {
        val start = config.startingScore
        val players = config.playerNames.map { name ->
            when (config.mode) {
                GameMode.X01_501, GameMode.X01_301, GameMode.X01_701, GameMode.X01_1001, GameMode.X01_CUSTOM ->
                    PlayerGameState(name = name, score = start, opened = !config.doubleIn)
                GameMode.CHECKOUT_PRACTICE ->
                    PlayerGameState(name = name, score = CHECKOUT_SEQUENCE[0])
                GameMode.BOBS_27 ->
                    PlayerGameState(name = name, score = 27)
                else -> PlayerGameState(name = name, score = config.startingScore)
            }
        }
        val initialTarget = when (config.mode) {
            GameMode.PRACTICE -> practiceTargetFor(config, players[0])?.label
            GameMode.CHECKOUT_PRACTICE -> "Checkout ${CHECKOUT_SEQUENCE[0]}"
            GameMode.BOBS_27 -> "D1"
            GameMode.SHANGHAI -> "Round 1 \u00b7 hit 1"
            else -> null
        }
        val firstScore = when (config.mode) {
            GameMode.CHECKOUT_PRACTICE -> CHECKOUT_SEQUENCE[0]
            else -> config.startingScore
        }
        return GameState(
            config = config, players = players, currentPlayer = 0, turnDart = 0,
            turnStartScore = firstScore, turnDarts = emptyList(), turns = emptyList(),
            winner = null, finished = false, turnNumber = 1, dartsThrownTotal = 0, lastEvent = null,
            legNumber = 1, setNumber = 1, practiceTarget = initialTarget, practiceGoal = practiceGoal(config),
            turnStartOpened = !config.doubleIn
        )
    }

    /** Rebuild the game state from the recorded throws. Deterministic: used for restart and undo. */
    fun replay(config: GameConfig, throws: List<DartThrow>): GameState {
        var state = newGame(config)
        for (t in throws) {
            if (state.finished) break
            state = applyThrow(state, t).first
        }
        return state
    }

    /** Apply one dart. Throws after the game is finished are rejected. */
    fun applyThrow(state: GameState, dart: DartThrow): Pair<GameState, ThrowOutcome> {
        if (state.finished) return state to ThrowOutcome(false, message = "The game is already finished")
        val base = when (state.config.mode) {
            GameMode.X01_501, GameMode.X01_301, GameMode.X01_701, GameMode.X01_1001, GameMode.X01_CUSTOM -> applyX01(state, dart.segment)
            GameMode.CRICKET -> applyCricket(state, dart.segment)
            GameMode.COUNT_UP -> applyCountUp(state, dart.segment)
            GameMode.AROUND_THE_CLOCK -> applyAroundTheClock(state, dart.segment)
            GameMode.PRACTICE -> applyPractice(state, dart.segment)
            GameMode.CHECKOUT_PRACTICE -> applyCheckoutPractice(state, dart.segment)
            GameMode.BOBS_27 -> applyBobs27(state, dart.segment)
            GameMode.SHANGHAI -> applyShanghai(state, dart.segment)
        }
        if (state.config.mode.isX01 && state.config.botPlayer >= 0 && base.second.accepted) {
            return playBotTurns(base.first, base.second)
        }
        return base
    }

    /**
     * After a throw ends the human turn, the bot plays its visit(s) at once. The bot darts are
     * generated from the game state only (deterministic), so replay and undo always rebuild the same game.
     */
    private fun playBotTurns(stateIn: GameState, humanOutcome: ThrowOutcome): Pair<GameState, ThrowOutcome> {
        val cfg = stateIn.config
        val botIndex = cfg.botPlayer
        if (botIndex < 0 || stateIn.finished || stateIn.currentPlayer != botIndex) return stateIn to humanOutcome
        val botName = stateIn.players[botIndex].name
        val turnsBefore = stateIn.turns.size
        var s = stateIn
        var lastMessage: String? = null
        var botCheckout = false
        var botFinished = false
        var botBust = false
        var guard = 0
        while (!s.finished && s.currentPlayer == botIndex && guard < 300) {
            guard++
            val seg = BotPlayer.nextDart(s)
            val (ns, no) = applyX01(s, seg)
            s = ns
            if (no.bust) botBust = true
            if (no.checkout) botCheckout = true
            if (no.gameFinished) botFinished = true
            if (no.message != null) lastMessage = no.message
        }
        val botTurns = s.turns.drop(turnsBefore).filter { it.playerIndex == botIndex }
        val botScored = botTurns.filter { !it.bust }.sumOf { it.scored }
        val summary = when {
            s.finished && lastMessage != null -> lastMessage
            s.lastEvent == "LEG" || s.lastEvent == "SET" -> lastMessage ?: "$botName wins the leg!"
            botTurns.isNotEmpty() && botTurns.all { it.bust } -> "$botName busts"
            else -> "$botName scores $botScored"
        }
        val combined = ThrowOutcome(
            accepted = true,
            bust = humanOutcome.bust,
            checkout = humanOutcome.checkout || botCheckout,
            gameFinished = humanOutcome.gameFinished || botFinished || s.finished,
            turnEnded = true,
            message = listOfNotNull(humanOutcome.message, summary).joinToString(" \u00b7 ").ifEmpty { null }
        )
        return s to combined
    }

    private fun nextPlayer(state: GameState, p: Int): Int = (p + 1) % state.players.size

    private fun isFinish(seg: Segment, rule: FinishRule): Boolean = when (rule) {
        FinishRule.ANY -> !seg.isMiss
        FinishRule.DOUBLE -> seg.isDouble
        FinishRule.MASTER -> seg.isDouble || seg.multiplier == 3
    }

    private fun applyX01(state: GameState, seg: Segment): Pair<GameState, ThrowOutcome> {
        val p = state.currentPlayer
        val player = state.players[p]
        val dartsInTurn = state.turnDart + 1
        val newTurnDarts = state.turnDarts + seg
        val dartsTotal = state.dartsThrownTotal + 1
        val start = state.turnStartScore
        val rule = state.config.outRule
        val doubleIn = state.config.doubleIn

        // Double-in: until the player hits a double (or the inner bull) the darts score nothing.
        var opened = player.opened
        var counted = true
        if (doubleIn && !opened) {
            if (seg.isDouble) opened = true else counted = false
        }
        val remaining = if (counted) player.score - seg.score else player.score

        var bust = false
        var checkout = false
        if (counted) {
            if (remaining < 0) bust = true
            else if (remaining == 0) {
                if (!isFinish(seg, rule)) bust = true else checkout = true
            } else if (rule == FinishRule.DOUBLE && remaining == 1) bust = true
        }

        val players = state.players.toMutableList()
        if (bust) {
            // The whole visit is void: score and double-in state return to the start of the visit.
            players[p] = player.copy(score = start, dartsThrown = player.dartsThrown + 1, opened = state.turnStartOpened)
            val rec = TurnRecord(state.turnNumber, p, newTurnDarts, start, start, 0, true, false, false, legNumber = state.legNumber)
            val next = nextPlayer(state, p)
            val ns = state.copy(
                players = players, currentPlayer = next, turnDart = 0, turnStartScore = players[next].score,
                turnDarts = emptyList(), turns = state.turns + rec, turnNumber = state.turnNumber + 1,
                dartsThrownTotal = dartsTotal, lastEvent = "BUST", turnStartOpened = players[next].opened
            )
            return ns to ThrowOutcome(true, bust = true, turnEnded = true, message = "Bust! ${player.name} stays on $start")
        }
        players[p] = player.copy(score = remaining, dartsThrown = player.dartsThrown + 1, opened = opened)
        if (checkout) {
            return completeX01Leg(state, players, p, newTurnDarts, dartsInTurn, dartsTotal, start)
        }
        if (dartsInTurn == 3) {
            val rec = TurnRecord(state.turnNumber, p, newTurnDarts, start, remaining, start - remaining, false, false, false, legNumber = state.legNumber)
            val next = nextPlayer(state, p)
            val ns = state.copy(
                players = players, currentPlayer = next, turnDart = 0, turnStartScore = players[next].score,
                turnDarts = emptyList(), turns = state.turns + rec, turnNumber = state.turnNumber + 1,
                dartsThrownTotal = dartsTotal, lastEvent = null, turnStartOpened = players[next].opened
            )
            return ns to ThrowOutcome(true, turnEnded = true)
        }
        val ns = state.copy(players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, dartsThrownTotal = dartsTotal)
        return ns to ThrowOutcome(true)
    }

    private fun completeX01Leg(
        state: GameState, playersIn: MutableList<PlayerGameState>, p: Int, newTurnDarts: List<Segment>,
        dartsInTurn: Int, dartsTotal: Int, startScore: Int
    ): Pair<GameState, ThrowOutcome> {
        val cfg = state.config
        val player = playersIn[p]
        val rec = TurnRecord(state.turnNumber, p, newTurnDarts, startScore, 0, startScore, false, true, true, legNumber = state.legNumber)
        val newLegs = player.legs + 1
        val totalLegs = player.legsWonTotal + 1
        val startNext = cfg.startingScore
        val resetOpened = !cfg.doubleIn

        if (newLegs >= cfg.legsToWin) {
            val newSets = player.sets + 1
            if (newSets >= cfg.setsToWin) {
                playersIn[p] = player.copy(score = 0, legs = newLegs, sets = newSets, legsWonTotal = totalLegs, setsWonTotal = player.setsWonTotal + 1)
                val ns = state.copy(
                    players = playersIn.toList(), turnDart = dartsInTurn, turnDarts = newTurnDarts,
                    turns = state.turns + rec, turnNumber = state.turnNumber + 1, winner = p, finished = true,
                    dartsThrownTotal = dartsTotal, lastEvent = "CHECKOUT", turnStartOpened = false
                )
                val kind = if (cfg.setsToWin > 1) " wins the match ${player.sets + 1} sets to ${player.sets}!" else " checks out!"
                return ns to ThrowOutcome(true, checkout = true, gameFinished = true, turnEnded = true, message = "${player.name}$kind")
            }
            // Set won; the match continues in a new set.
            for (i in playersIn.indices) {
                val pl = playersIn[i]
                playersIn[i] = if (i == p) {
                    pl.copy(score = startNext, legs = 0, sets = newSets, legsWonTotal = totalLegs, setsWonTotal = pl.setsWonTotal + 1, opened = resetOpened)
                } else {
                    pl.copy(score = startNext, legs = 0, opened = resetOpened)
                }
            }
            val ns = state.copy(
                players = playersIn.toList(), currentPlayer = p, turnDart = 0, turnStartScore = startNext,
                turnDarts = emptyList(), turns = state.turns + rec, turnNumber = state.turnNumber + 1,
                legNumber = 1, setNumber = state.setNumber + 1, dartsThrownTotal = dartsTotal, lastEvent = "SET",
                turnStartOpened = resetOpened
            )
            return ns to ThrowOutcome(true, checkout = true, turnEnded = true, message = "${player.name} wins the set ${player.sets + 1}-${playersIn.indices.filter { it != p }.maxOfOrNull { playersIn[it].sets } ?: 0}!")
        }
        // Leg won; the match continues in a new leg. The winner of the leg throws first.
        for (i in playersIn.indices) {
            val pl = playersIn[i]
            playersIn[i] = if (i == p) {
                pl.copy(score = startNext, legs = newLegs, legsWonTotal = totalLegs, opened = resetOpened)
            } else {
                pl.copy(score = startNext, opened = resetOpened)
            }
        }
        val ns = state.copy(
            players = playersIn.toList(), currentPlayer = p, turnDart = 0, turnStartScore = startNext,
            turnDarts = emptyList(), turns = state.turns + rec, turnNumber = state.turnNumber + 1,
            legNumber = state.legNumber + 1, dartsThrownTotal = dartsTotal, lastEvent = "LEG",
            turnStartOpened = resetOpened
        )
        return ns to ThrowOutcome(true, checkout = true, turnEnded = true, message = "${player.name} wins the leg!")
    }

    private fun applyCricket(state: GameState, seg: Segment): Pair<GameState, ThrowOutcome> {
        val p = state.currentPlayer
        val player = state.players[p]
        val dartsInTurn = state.turnDart + 1
        val newTurnDarts = state.turnDarts + seg
        val dartsTotal = state.dartsThrownTotal + 1
        val targets = BoardDimensions.CRICKET_TARGETS
        val idx = targets.indexOf(seg.number)

        var newMarks = player.marks
        var pointsAdded = 0
        if (idx >= 0 && !seg.isMiss) {
            val before = player.marks[idx]
            val total = before + seg.cricketMarks
            val after = minOf(3, total)
            val extra = (total - 3).coerceAtLeast(0)
            newMarks = player.marks.toMutableList().also { it[idx] = after }
            if (extra > 0) {
                val opponentOpen = state.players.withIndex().any { (i, pl) -> i != p && pl.marks[idx] < 3 }
                if (opponentOpen) pointsAdded = extra * targets[idx]
            }
        }
        val newPoints = player.points + pointsAdded
        val players = state.players.toMutableList()
        players[p] = player.copy(marks = newMarks, points = newPoints, dartsThrown = player.dartsThrown + 1)

        val allClosed = newMarks.all { it >= 3 }
        val oppMax = players.withIndex().filter { it.index != p }.maxOfOrNull { it.value.points } ?: 0
        val win = allClosed && newPoints > oppMax

        if (win) {
            val rec = TurnRecord(state.turnNumber, p, newTurnDarts, player.points, newPoints, pointsAdded, false, false, true, legNumber = state.legNumber)
            val ns = state.copy(
                players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, turns = state.turns + rec,
                turnNumber = state.turnNumber + 1, winner = p, finished = true,
                dartsThrownTotal = dartsTotal, lastEvent = "WIN"
            )
            return ns to ThrowOutcome(true, gameFinished = true, turnEnded = true, message = "${player.name} wins Cricket!")
        }
        if (dartsInTurn == 3) {
            val rec = TurnRecord(state.turnNumber, p, newTurnDarts, player.points, newPoints, pointsAdded, false, false, false, legNumber = state.legNumber)
            val next = nextPlayer(state, p)
            val ns = state.copy(
                players = players, currentPlayer = next, turnDart = 0, turnStartScore = 0,
                turnDarts = emptyList(), turns = state.turns + rec, turnNumber = state.turnNumber + 1,
                dartsThrownTotal = dartsTotal, lastEvent = null
            )
            return ns to ThrowOutcome(true, turnEnded = true)
        }
        val ns = state.copy(players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, dartsThrownTotal = dartsTotal)
        return ns to ThrowOutcome(true)
    }

    private fun applyCountUp(state: GameState, seg: Segment): Pair<GameState, ThrowOutcome> {
        val p = state.currentPlayer
        val player = state.players[p]
        val dartsInTurn = state.turnDart + 1
        val newTurnDarts = state.turnDarts + seg
        val dartsTotal = state.dartsThrownTotal + 1
        val newScore = player.score + seg.score
        val players = state.players.toMutableList()
        players[p] = player.copy(score = newScore, dartsThrown = player.dartsThrown + 1)
        val perPlayer = state.config.totalDartsPerPlayer ?: 24
        val allDone = players.all { it.dartsThrown >= perPlayer }
        val turnDone = dartsInTurn == 3 || allDone

        if (!turnDone) {
            val ns = state.copy(players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, dartsThrownTotal = dartsTotal)
            return ns to ThrowOutcome(true)
        }
        val rec = TurnRecord(state.turnNumber, p, newTurnDarts, state.turnStartScore, newScore, newTurnDarts.sumOf { it.score }, false, false, allDone, legNumber = state.legNumber)
        if (allDone) {
            var best = 0
            for (i in players.indices) if (players[i].score > players[best].score) best = i
            val ns = state.copy(
                players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, turns = state.turns + rec,
                turnNumber = state.turnNumber + 1, winner = best, finished = true,
                dartsThrownTotal = dartsTotal, lastEvent = "WIN"
            )
            return ns to ThrowOutcome(true, gameFinished = true, turnEnded = true, message = "${players[best].name} wins with ${players[best].score}")
        }
        val next = nextPlayer(state, p)
        val ns = state.copy(
            players = players, currentPlayer = next, turnDart = 0, turnStartScore = players[next].score,
            turnDarts = emptyList(), turns = state.turns + rec, turnNumber = state.turnNumber + 1,
            dartsThrownTotal = dartsTotal, lastEvent = null
        )
        return ns to ThrowOutcome(true, turnEnded = true)
    }

    private fun applyAroundTheClock(state: GameState, seg: Segment): Pair<GameState, ThrowOutcome> {
        val p = state.currentPlayer
        val player = state.players[p]
        val dartsInTurn = state.turnDart + 1
        val newTurnDarts = state.turnDarts + seg
        val dartsTotal = state.dartsThrownTotal + 1
        val targets = state.config.atcTargets
        val idx = player.atcProgress
        val hit = idx < targets.size && !seg.isMiss && seg.number == targets[idx]
        val newIdx = if (hit) idx + 1 else idx
        val done = newIdx >= targets.size
        val players = state.players.toMutableList()
        players[p] = player.copy(atcProgress = newIdx, dartsThrown = player.dartsThrown + 1)

        if (done) {
            val rec = TurnRecord(state.turnNumber, p, newTurnDarts, idx, newIdx, 1, false, false, true, legNumber = state.legNumber)
            val ns = state.copy(
                players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, turns = state.turns + rec,
                turnNumber = state.turnNumber + 1, winner = p, finished = true,
                dartsThrownTotal = dartsTotal, lastEvent = "WIN"
            )
            return ns to ThrowOutcome(true, gameFinished = true, turnEnded = true, message = "${player.name} completes the clock!")
        }
        if (dartsInTurn == 3) {
            val rec = TurnRecord(state.turnNumber, p, newTurnDarts, idx, newIdx, newIdx - idx, false, false, false, legNumber = state.legNumber)
            val next = nextPlayer(state, p)
            val ns = state.copy(
                players = players, currentPlayer = next, turnDart = 0, turnStartScore = 0,
                turnDarts = emptyList(), turns = state.turns + rec, turnNumber = state.turnNumber + 1,
                dartsThrownTotal = dartsTotal, lastEvent = null
            )
            return ns to ThrowOutcome(true, turnEnded = true)
        }
        val ns = state.copy(players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, dartsThrownTotal = dartsTotal)
        return ns to ThrowOutcome(true)
    }

    // ------------------------------------------------------------------ Practice

    private fun applyPractice(state: GameState, seg: Segment): Pair<GameState, ThrowOutcome> {
        val cfg = state.config
        val p = state.currentPlayer
        val player = state.players[p]
        val dartsInTurn = state.turnDart + 1
        val newTurnDarts = state.turnDarts + seg
        val dartsTotal = state.dartsThrownTotal + 1
        val drill = cfg.practiceDrill
        val target = practiceTargetFor(cfg, player) ?: Segment.single(1)
        val hit = when (drill) {
            PracticeDrill.AROUND_THE_CLOCK -> !seg.isMiss && seg.number == target.number
            PracticeDrill.DOUBLES, PracticeDrill.TRIPLES, PracticeDrill.RANDOM_TARGET -> seg == target
            PracticeDrill.BULLSEYE -> seg.isBull
        }
        val attempts = player.practiceAttempts + 1
        val hits = player.practiceHits + if (hit) 1 else 0
        var targetIdx = player.practiceTargetIndex
        var cycles = player.practiceCycles
        if (drill == PracticeDrill.AROUND_THE_CLOCK && hit) {
            targetIdx++
            if (targetIdx >= cfg.atcTargets.size) { targetIdx = 0; cycles++ }
        }
        val pointsAdded = if (hit) seg.score else 0
        val newScore = player.score + pointsAdded
        val players = state.players.toMutableList()
        players[p] = player.copy(
            score = newScore, dartsThrown = player.dartsThrown + 1, practiceHits = hits,
            practiceAttempts = attempts, practiceTargetIndex = targetIdx, practiceCycles = cycles
        )
        val pDone = practiceDone(cfg, players[p])
        val turnDone = dartsInTurn == 3 || pDone
        if (!turnDone) {
            val ns = state.copy(
                players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, dartsThrownTotal = dartsTotal,
                practiceTarget = practiceTargetFor(cfg, players[p])?.label, practiceGoal = practiceGoal(cfg)
            )
            return ns to ThrowOutcome(true)
        }
        val allDone = players.all { practiceDone(cfg, it) }
        val rec = TurnRecord(state.turnNumber, p, newTurnDarts, state.turnStartScore, newScore, newScore - state.turnStartScore, false, false, allDone, legNumber = state.legNumber)
        if (allDone) {
            var best = 0
            for (i in players.indices) if (players[i].practiceHits > players[best].practiceHits) best = i
            val ns = state.copy(
                players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, turns = state.turns + rec,
                turnNumber = state.turnNumber + 1, winner = best, finished = true, dartsThrownTotal = dartsTotal,
                lastEvent = "WIN", practiceTarget = null, practiceGoal = practiceGoal(cfg)
            )
            return ns to ThrowOutcome(true, gameFinished = true, turnEnded = true, message = "${players[best].name} finishes the drill: ${players[best].practiceHits} hits in ${players[best].practiceAttempts} darts")
        }
        var next = nextPlayer(state, p)
        var guard = 0
        while (!practiceDone(cfg, players[next]) && next != p && guard < players.size) {
            next = nextPlayer(state, next); guard++
        }
        if (practiceDone(cfg, players[next])) next = nextPlayer(state, p)
        val ns = state.copy(
            players = players, currentPlayer = next, turnDart = 0, turnStartScore = players[next].score,
            turnDarts = emptyList(), turns = state.turns + rec, turnNumber = state.turnNumber + 1,
            dartsThrownTotal = dartsTotal, lastEvent = if (hit) "PRACTICE_HIT" else null,
            practiceTarget = practiceTargetFor(cfg, players[next])?.label, practiceGoal = practiceGoal(cfg)
        )
        return ns to ThrowOutcome(true, turnEnded = true)
    }

    private fun applyCheckoutPractice(state: GameState, seg: Segment): Pair<GameState, ThrowOutcome> {
        val cfg = state.config
        val p = state.currentPlayer
        val player = state.players[p]
        val dartsInTurn = state.turnDart + 1
        val newTurnDarts = state.turnDarts + seg
        val dartsTotal = state.dartsThrownTotal + 1
        val targetStart = state.turnStartScore
        val remaining = player.score - seg.score
        val success = remaining == 0 && seg.isDouble
        val failNow = !success && (remaining <= 1 || dartsInTurn == 3)
        if (!success && !failNow) {
            val players = state.players.toMutableList()
            players[p] = player.copy(score = remaining, dartsThrown = player.dartsThrown + 1)
            return state.copy(players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, dartsThrownTotal = dartsTotal) to ThrowOutcome(true)
        }
        val attempts = player.practiceAttempts + 1
        val hits = player.practiceHits + if (success) 1 else 0
        val done = attempts >= cfg.practiceRounds
        val nextIdx = attempts % CHECKOUT_SEQUENCE.size
        val players = state.players.toMutableList()
        players[p] = player.copy(
            score = if (done) 0 else CHECKOUT_SEQUENCE[nextIdx], dartsThrown = player.dartsThrown + 1,
            practiceAttempts = attempts, practiceHits = hits, practiceTargetIndex = nextIdx
        )
        val rec = TurnRecord(state.turnNumber, p, newTurnDarts, targetStart, if (success) 0 else remaining.coerceAtLeast(0), if (success) 1 else 0, false, success, false, legNumber = state.legNumber)
        val allDone = players.all { it.practiceAttempts >= cfg.practiceRounds }
        if (allDone) {
            var best = 0
            for (i in players.indices) if (players[i].practiceHits > players[best].practiceHits) best = i
            val ns = state.copy(
                players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, turns = state.turns + rec,
                turnNumber = state.turnNumber + 1, winner = best, finished = true, dartsThrownTotal = dartsTotal,
                lastEvent = "WIN", practiceTarget = null, practiceGoal = practiceGoal(cfg)
            )
            return ns to ThrowOutcome(true, checkout = success, gameFinished = true, turnEnded = true, message = "${players[best].name} checked out ${players[best].practiceHits} of ${players[best].practiceAttempts}")
        }
        var next = nextPlayer(state, p)
        var guard = 0
        while (players[next].practiceAttempts >= cfg.practiceRounds && guard < players.size) {
            next = nextPlayer(state, next); guard++
        }
        val nextScore = CHECKOUT_SEQUENCE[players[next].practiceTargetIndex % CHECKOUT_SEQUENCE.size]
        players[next] = players[next].copy(score = nextScore)
        val ns = state.copy(
            players = players, currentPlayer = next, turnDart = 0, turnStartScore = nextScore, turnDarts = emptyList(),
            turns = state.turns + rec, turnNumber = state.turnNumber + 1, dartsThrownTotal = dartsTotal,
            lastEvent = if (success) "CHECKOUT" else null, practiceTarget = "Checkout $nextScore", practiceGoal = practiceGoal(cfg)
        )
        val msg = if (success) "Checkout $targetStart done!" else "Missed $targetStart"
        return ns to ThrowOutcome(true, checkout = success, turnEnded = true, message = msg)
    }

    // ------------------------------------------------------------------ Bob's 27

    private fun applyBobs27(state: GameState, seg: Segment): Pair<GameState, ThrowOutcome> {
        val cfg = state.config
        val p = state.currentPlayer
        val player = state.players[p]
        val totalRounds = if (cfg.bobIncludesBull) 21 else 20
        val round = state.turnNumber
        val target = if (round <= 20) Segment.double(round) else Segment.INNER_BULL
        val dartsInTurn = state.turnDart + 1
        val newTurnDarts = state.turnDarts + seg
        val dartsTotal = state.dartsThrownTotal + 1
        val players = state.players.toMutableList()
        if (dartsInTurn < 3) {
            players[p] = player.copy(dartsThrown = player.dartsThrown + 1)
            return state.copy(players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, dartsThrownTotal = dartsTotal) to ThrowOutcome(true)
        }
        val turnSum = newTurnDarts.sumOf { if (it == target) it.score else 0 }
        val delta = if (turnSum == 0) -27 else turnSum
        val raw = player.score + delta
        val newScore = if (raw < 0) 0 else raw
        val eliminated = raw < 0
        players[p] = player.copy(score = newScore, dartsThrown = player.dartsThrown + 1, eliminated = eliminated)
        val rec = TurnRecord(round, p, newTurnDarts, player.score, newScore, delta, eliminated, false, false, legNumber = state.legNumber)

        // Find the next player in this round; when the round is complete move to the next double.
        var next = -1
        for (k in 1 until players.size) {
            val idx = (p + k) % players.size
            if (idx <= p) break // wrapped around: this round is complete
            if (!players[idx].eliminated) { next = idx; break }
        }
        var nextRound = round
        if (next < 0) {
            next = players.indices.firstOrNull { !players[it].eliminated } ?: -1
            nextRound = round + 1
        }
        val finished = next < 0 || nextRound > totalRounds
        if (finished) {
            var best = 0
            for (i in players.indices) if (players[i].score > players[best].score) best = i
            val ns = state.copy(
                players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, turns = state.turns + rec,
                turnNumber = nextRound, winner = best, finished = true, dartsThrownTotal = dartsTotal,
                lastEvent = "WIN", practiceTarget = null
            )
            return ns to ThrowOutcome(true, gameFinished = true, turnEnded = true, message = "${players[best].name} finishes Bob's 27 with ${players[best].score}")
        }
        val nextTarget = if (nextRound <= 20) Segment.double(nextRound).label else "BULL"
        val ns = state.copy(
            players = players, currentPlayer = next, turnDart = 0, turnStartScore = 0, turnDarts = emptyList(),
            turns = state.turns + rec, turnNumber = nextRound, dartsThrownTotal = dartsTotal,
            lastEvent = if (turnSum == 0) "BOB27_MISS" else null, practiceTarget = nextTarget
        )
        return ns to ThrowOutcome(true, turnEnded = true, message = if (turnSum == 0) "${player.name} misses D$round or bull: -27 (now $newScore)" else "${player.name} scores $turnSum on ${if (round <= 20) "D$round" else "bull"} (now $newScore)")
    }

    // ------------------------------------------------------------------ Shanghai

    /** Shanghai: rounds 1..20, three darts at the round number. Single, double and triple of it in one visit wins at once. */
    private fun applyShanghai(state: GameState, seg: Segment): Pair<GameState, ThrowOutcome> {
        val p = state.currentPlayer
        val player = state.players[p]
        val round = state.turnNumber.coerceIn(1, 20)
        val dartsInTurn = state.turnDart + 1
        val newTurnDarts = state.turnDarts + seg
        val dartsTotal = state.dartsThrownTotal + 1
        val scored = if (!seg.isMiss && seg.number == round) seg.score else 0
        val newScore = player.score + scored
        val visit = newTurnDarts.filter { !it.isMiss && it.number == round }
        val shanghai = visit.any { it.multiplier == 1 } && visit.any { it.multiplier == 2 } && visit.any { it.multiplier == 3 }
        val players = state.players.toMutableList()
        players[p] = player.copy(score = newScore, dartsThrown = player.dartsThrown + 1)

        if (shanghai) {
            val rec = TurnRecord(round, p, newTurnDarts, player.score, newScore, newScore - player.score, false, false, true, legNumber = state.legNumber)
            val ns = state.copy(
                players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, turns = state.turns + rec,
                turnNumber = round + 1, winner = p, finished = true, dartsThrownTotal = dartsTotal,
                lastEvent = "WIN", practiceTarget = null
            )
            return ns to ThrowOutcome(true, gameFinished = true, turnEnded = true, message = "${player.name} hits Shanghai on $round!")
        }
        if (dartsInTurn < 3) {
            val ns = state.copy(players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, dartsThrownTotal = dartsTotal)
            return ns to ThrowOutcome(true)
        }
        val rec = TurnRecord(round, p, newTurnDarts, player.score, newScore, newScore - player.score, false, false, false, legNumber = state.legNumber)
        val next = nextPlayer(state, p)
        val nextRound = if (next == 0) round + 1 else round
        if (nextRound > 20) {
            var best = 0
            for (i in players.indices) if (players[i].score > players[best].score) best = i
            val ns = state.copy(
                players = players, turnDart = dartsInTurn, turnDarts = newTurnDarts, turns = state.turns + rec,
                turnNumber = nextRound, winner = best, finished = true, dartsThrownTotal = dartsTotal,
                lastEvent = "WIN", practiceTarget = null
            )
            return ns to ThrowOutcome(true, gameFinished = true, turnEnded = true, message = "${players[best].name} wins Shanghai with ${players[best].score}")
        }
        val ns = state.copy(
            players = players, currentPlayer = next, turnDart = 0, turnStartScore = 0, turnDarts = emptyList(),
            turns = state.turns + rec, turnNumber = nextRound, dartsThrownTotal = dartsTotal,
            lastEvent = null, practiceTarget = "Round $nextRound \u00b7 hit $nextRound"
        )
        return ns to ThrowOutcome(true, turnEnded = true)
    }
}

/** Deterministic bot opponent for X01. Its darts come from the game state, so replay and undo give the same result. */
object BotPlayer {
    /** One roll in [0, 1) derived from the bot seed and the current dart count. */
    private fun roll(state: GameState): Double {
        var x = state.config.practiceSeed.toLong() * -7046029254386353131L +
            (state.dartsThrownTotal + 1).toLong() * -4417276706812531889L +
            state.turnNumber.toLong() * 0x632BE59BD9B4E019L
        x = x xor (x ushr 33)
        x *= -49064778989728563L
        x = x xor (x ushr 33)
        x *= -4265267296055464877L
        x = x xor (x ushr 33)
        return ((x ushr 11).toDouble() / (1L shl 53).toDouble()).let { if (it < 0) it + 1.0 else it }
    }

    private fun missOf(aim: Segment): Segment = when {
        aim.isBull -> Segment.MISS
        aim.multiplier == 1 -> Segment.MISS
        // A missed D1 must not leave 1: it stays on 2 for another attempt.
        aim.isDouble && aim.number == 1 -> Segment.MISS
        aim.number in 1..20 -> Segment.single(aim.number)
        else -> Segment.MISS
    }

    /** Next dart for the bot in the current state. Only call when it is the bot's turn in an X01 game. */
    fun nextDart(state: GameState): Segment {
        val cfg = state.config
        val player = state.players[cfg.botPlayer]
        // The scoring and checkout model loses points to busts and missed doubles, so it aims a
        // little above the label to land the measured 3-dart average near the chosen level.
        val avg = cfg.botAverage * 1.19
        val k = ((avg - 30.0) / 70.0).coerceIn(0.05, 1.0)
        val rng = roll(state)

        // One point left is a dead end in double-out and master-out: do not throw a bust.
        if (player.score == 1 && cfg.outRule != FinishRule.ANY) return Segment.MISS

        // Double-in: the bot must open on a double first.
        if (cfg.doubleIn && !player.opened) {
            val aim = Segment.double(20)
            return if (rng < 0.10 + 0.35 * k) aim else missOf(aim)
        }

        // Checkout range: follow the real checkout route, one dart at a time.
        val remaining = player.score
        val dartsLeft = 3 - state.turnDart
        if (remaining in 2..170 && dartsLeft >= 1) {
            val route = CheckoutCalculator.suggest(remaining, dartsLeft, cfg.outRule)
            if (route != null) {
                val aim = route.darts.first()
                val hitProb = when {
                    aim.number == 25 && aim.multiplier >= 2 -> 0.10 + 0.40 * k
                    aim.isDouble -> 0.15 + 0.45 * k
                    aim.multiplier == 3 -> 0.15 + 0.55 * k
                    else -> 0.40 + 0.50 * k
                }
                return if (rng < hitProb) aim else missOf(aim)
            }
        }

        // Scoring: aim at triple 20 with accuracy set by the 3-dart average.
        val perDart = avg / 3.0
        val pTriple = ((perDart - 7.5) / 60.0).coerceIn(0.02, 0.70)
        return when {
            rng < pTriple -> Segment.triple(20)
            rng < pTriple + 0.30 -> Segment.single(20)
            rng < pTriple + 0.36 -> Segment.single(5)
            rng < pTriple + 0.42 -> Segment.single(1)
            else -> Segment.MISS
        }
    }
}

/** 3-dart checkout routes for X01. Searches over real segments; prefer high first darts. */
object CheckoutCalculator {
    data class Route(val darts: List<Segment>) {
        val label: String get() = darts.joinToString(" ") { it.label }
    }

    private val setupDarts: List<Segment> = buildList {
        for (n in 20 downTo 1) add(Segment.triple(n))
        add(Segment.OUTER_BULL)
        for (n in 20 downTo 1) add(Segment.single(n))
        add(Segment.INNER_BULL)
    }

    fun suggest(score: Int, dartsLeft: Int = 3, doubleOut: Boolean = true): Route? =
        suggest(score, dartsLeft, if (doubleOut) FinishRule.DOUBLE else FinishRule.ANY)

    private val routeSetupDarts: List<Segment> = buildList {
        for (n in 20 downTo 1) add(Segment.triple(n))
        for (n in 20 downTo 1) add(Segment.single(n))
        add(Segment.OUTER_BULL)
    }

    private fun finishDarts(rule: FinishRule): List<Segment> = buildList {
        add(Segment.INNER_BULL)
        when (rule) {
            FinishRule.DOUBLE -> for (n in 20 downTo 1) add(Segment.double(n))
            FinishRule.MASTER -> {
                for (n in 20 downTo 1) add(Segment.double(n))
                for (n in 20 downTo 1) add(Segment.triple(n))
            }
            FinishRule.ANY -> {
                for (n in 20 downTo 1) add(Segment.double(n))
                for (n in 20 downTo 1) add(Segment.triple(n))
                for (n in 20 downTo 1) add(Segment.single(n))
                add(Segment.OUTER_BULL)
            }
        }
    }

    /** Up to [limit] checkout routes from [score] with [dartsLeft] darts, honouring [rule]. */
    fun suggestRoutes(score: Int, dartsLeft: Int = 3, rule: FinishRule = FinishRule.DOUBLE, favouriteDouble: Int = 0, limit: Int = 3): List<Route> {
        if (score <= 0 || dartsLeft <= 0 || limit <= 0) return emptyList()
        val maxDarts = minOf(dartsLeft, 3)
        val allFinishes = finishDarts(rule)
        val favourite = when {
            favouriteDouble in 1..20 -> Segment.double(favouriteDouble)
            favouriteDouble == 25 -> Segment.INNER_BULL
            else -> null
        }
        val out = ArrayList<List<Segment>>()
        fun search(finishes: List<Segment>, cap: Int) {
            val memo = HashMap<Long, Boolean>()
            fun can(rem: Int, darts: Int): Boolean {
                if (rem <= 0 || darts <= 0) return false
                val key = rem.toLong() * 8 + darts
                memo[key]?.let { return it }
                var ok = finishes.any { it.score == rem }
                if (!ok && darts > 1) {
                    for (s in routeSetupDarts) {
                        if (s.score >= rem) continue
                        if (can(rem - s.score, darts - 1)) { ok = true; break }
                    }
                }
                memo[key] = ok
                return ok
            }
            fun collect(rem: Int, darts: Int, path: List<Segment>) {
                if (out.size >= cap) return
                for (f in finishes) {
                    if (out.size >= cap) return
                    if (f.score == rem) {
                        val route = path + f
                        if (out.none { it == route }) out.add(route)
                    }
                }
                if (out.size >= cap || darts == 1) return
                for (s in routeSetupDarts) {
                    if (s.score >= rem) continue
                    val next = rem - s.score
                    if (rule != FinishRule.ANY && next == 1) continue
                    if (!can(next, darts - 1)) continue
                    collect(next, darts - 1, path + s)
                    if (out.size >= cap) return
                }
            }
            if (can(score, maxDarts)) collect(score, maxDarts, emptyList())
        }
        if (favourite != null) search(listOf(favourite), limit)
        if (out.size < limit) search(allFinishes, limit)
        return out.map { Route(it) }
    }

    /** Best route (with the favourite double where possible) for every score from 2 to 170. */
    fun table(rule: FinishRule = FinishRule.DOUBLE, favouriteDouble: Int = 0): List<Pair<Int, Route>> =
        tableCache.getOrPut("${rule.name}:$favouriteDouble") {
            (2..170).mapNotNull { score -> suggestRoutes(score, 3, rule, favouriteDouble, 1).firstOrNull()?.let { score to it } }
        }

    private val tableCache = java.util.concurrent.ConcurrentHashMap<String, List<Pair<Int, Route>>>()

    fun suggest(score: Int, dartsLeft: Int, rule: FinishRule): Route? {
        if (score <= 0 || dartsLeft <= 0) return null
        val memo = HashMap<Long, List<Segment>?>()
        fun search(remaining: Int, left: Int): List<Segment>? {
            val key = remaining.toLong() * 8 + left * 2 + if (rule == FinishRule.DOUBLE) 1 else 0
            if (memo.containsKey(key)) return memo[key]
            val res: List<Segment>? = run {
                val direct = directFinish(remaining, rule)
                if (direct != null) return@run listOf(direct)
                if (left <= 1) return@run null
                for (s in setupDarts) {
                    if (s.score >= remaining) continue
                    val rem = remaining - s.score
                    if (rule != FinishRule.ANY && (rem == 1 || rem <= 0)) continue
                    val sub = search(rem, left - 1)
                    if (sub != null) return@run listOf(s) + sub
                }
                null
            }
            memo[key] = res
            return res
        }
        return search(score, minOf(dartsLeft, 3))?.let { Route(it) }
    }

    private fun directFinish(remaining: Int, rule: FinishRule): Segment? {
        if (remaining <= 0) return null
        if (remaining == 50) return Segment.INNER_BULL
        if (rule == FinishRule.ANY) {
            for (n in 20 downTo 1) if (3 * n == remaining) return Segment.triple(n)
            for (n in 20 downTo 1) if (2 * n == remaining) return Segment.double(n)
            if (remaining == 25) return Segment.OUTER_BULL
            for (n in 20 downTo 1) if (n == remaining) return Segment.single(n)
            return null
        }
        if (rule == FinishRule.MASTER && remaining % 3 == 0 && remaining / 3 in 1..20) return Segment.triple(remaining / 3)
        if (remaining in 2..40 && remaining % 2 == 0) return Segment.double(remaining / 2)
        return null
    }
}

data class PlayerStats(
    val playerIndex: Int,
    val name: String,
    val dartsThrown: Int,
    val scored: Int,
    val average: Double,
    val highestCheckout: Int,
    val checkouts: Int,
    val count100Plus: Int,
    val count140Plus: Int,
    val count180s: Int,
    val bulls: Int,
    val marksPerRound: Double,
    val targetsHit: Int,
    val turns: Int,
    // --- 3.0 additions ---
    val firstNinePoints: Int = 0,
    val firstNineDarts: Int = 0,
    val firstNineAverage: Double = 0.0,
    val checkoutAttempts: Int = 0,
    val checkoutPercent: Double = 0.0,
    val doubleAttempts: Int = 0,
    val doubleHits: Int = 0,
    val doubleAccuracy: Double = 0.0,
    /** Turn scores in 3-dart visits, 9 bands: 0-39, 40-59, 60-79, 80-99, 100-119, 120-139, 140-159, 160-179, 180. */
    val distribution: List<Int> = List(9) { 0 },
    val legsWon: Int = 0,
    val setsWon: Int = 0,
    val practiceHits: Int = 0,
    val practiceAttempts: Int = 0,
    val practiceAccuracy: Double = 0.0,
    val won: Boolean = false
)

object MatchStats {
    private val SCORE_BANDS = intArrayOf(0, 40, 60, 80, 100, 120, 140, 160, 180)

    private fun bandOf(score: Int): Int {
        var idx = 0
        for (i in SCORE_BANDS.indices) if (score >= SCORE_BANDS[i]) idx = i
        return idx.coerceIn(0, 8)
    }

    private fun isDoubleFinishScore(score: Int): Boolean = score == 50 || (score in 2..40 && score % 2 == 0)

    fun compute(state: GameState): List<PlayerStats> {
        val mode = state.config.mode
        return state.players.mapIndexed { i, player ->
            val turns = state.turns.filter { it.playerIndex == i }
            val liveDarts = if (!state.finished && state.currentPlayer == i) state.turnDarts else emptyList()
            val allDarts = turns.flatMap { it.darts } + liveDarts
            val dartsThrown = allDarts.size
            val scored = when {
                mode.isX01 -> turns.sumOf { if (it.bust) 0 else it.scored }
                mode == GameMode.COUNT_UP -> turns.sumOf { it.scored } + liveDarts.sumOf { it.score }
                mode == GameMode.CRICKET -> player.points
                mode == GameMode.AROUND_THE_CLOCK -> player.atcProgress
                mode == GameMode.BOBS_27 -> player.score
                else -> player.score
            }
            val average = when {
                mode.isX01 || mode == GameMode.COUNT_UP -> if (dartsThrown > 0) scored * 3.0 / dartsThrown else 0.0
                else -> 0.0
            }
            val countingTurns = turns.filter { !it.bust && it.darts.isNotEmpty() }
            val checkouts = turns.filter { it.checkout }
            val highestCheckout = checkouts.maxOfOrNull { maxOf(it.startScore, it.scored) } ?: 0
            val c100 = countingTurns.count { it.scored >= 100 && it.darts.size == 3 }
            val c140 = countingTurns.count { it.scored >= 140 && it.darts.size == 3 }
            val c180 = countingTurns.count { it.scored == 180 && it.darts.size == 3 }
            val bulls = allDarts.count { it.number == 25 }

            // Cricket marks per round: marks credited up to 3 per target for this player's darts.
            var mpr = 0.0
            if (mode == GameMode.CRICKET) {
                val targets = BoardDimensions.CRICKET_TARGETS
                val marks = IntArray(targets.size)
                var credited = 0
                for (d in allDarts) {
                    val idx = targets.indexOf(d.number)
                    if (idx < 0 || d.isMiss) continue
                    val before = marks[idx]
                    val after = minOf(3, before + d.cricketMarks)
                    credited += after - before
                    marks[idx] = after
                }
                mpr = if (dartsThrown > 0) credited * 3.0 / dartsThrown else 0.0
            }

            // First-nine average: first 3 turns of every leg.
            var fnPoints = 0
            var fnDarts = 0
            val fnAverage: Double
            if (mode.isX01) {
                for (t in turns.take(3)) {
                    fnDarts += t.darts.size
                    fnPoints += if (t.bust) 0 else t.scored
                }
                fnAverage = if (fnDarts > 0) fnPoints * 3.0 / fnDarts else 0.0
            } else fnAverage = 0.0

            // Checkout percentage and double accuracy from real X01 turns.
            var checkoutAttempts = 0
            var doubleAttempts = 0
            var doubleHits = 0
            val distribution = IntArray(9)
            if (mode.isX01) {
                for (t in turns) {
                    if (t.startScore in 2..170) checkoutAttempts++
                }
                for (t in turns) {
                    var remaining = t.startScore
                    for (d in t.darts) {
                        if (isDoubleFinishScore(remaining)) {
                            doubleAttempts++
                            if (d.isDouble && d.score == remaining) doubleHits++
                        }
                        remaining -= d.score
                        if (remaining <= 0) break
                    }
                }
            }
            if (mode.isX01 || mode == GameMode.COUNT_UP) {
                for (t in countingTurns) if (t.darts.size == 3) distribution[bandOf(t.scored)]++
            }
            val checkoutPercent = if (checkoutAttempts > 0) checkouts.size * 100.0 / checkoutAttempts else 0.0
            val doubleAccuracy = if (doubleAttempts > 0) doubleHits * 100.0 / doubleAttempts else 0.0
            val practiceAccuracy = if (player.practiceAttempts > 0) player.practiceHits * 100.0 / player.practiceAttempts else 0.0

            PlayerStats(
                playerIndex = i, name = player.name, dartsThrown = dartsThrown, scored = scored, average = average,
                highestCheckout = highestCheckout, checkouts = checkouts.size, count100Plus = c100,
                count140Plus = c140, count180s = c180, bulls = bulls, marksPerRound = mpr,
                targetsHit = player.atcProgress, turns = turns.size + (if (liveDarts.isNotEmpty()) 1 else 0),
                firstNinePoints = fnPoints, firstNineDarts = fnDarts, firstNineAverage = fnAverage,
                checkoutAttempts = checkoutAttempts, checkoutPercent = checkoutPercent,
                doubleAttempts = doubleAttempts, doubleHits = doubleHits, doubleAccuracy = doubleAccuracy,
                distribution = distribution.toList(), legsWon = player.legsWonTotal, setsWon = player.setsWonTotal,
                practiceHits = player.practiceHits, practiceAttempts = player.practiceAttempts,
                practiceAccuracy = practiceAccuracy, won = state.finished && state.winner == i
            )
        }
    }

    /**
     * Fewest darts in a won leg for each player (X01 only); 0 when the player has not won a leg.
     * A leg ends on the checkout turn, so the dart counts of all players restart after it.
     */
    fun bestLegDarts(state: GameState): List<Int> {
        val best = IntArray(state.players.size)
        if (!state.config.mode.isX01) return best.toList()
        val legDarts = IntArray(state.players.size)
        for (t in state.turns) {
            if (t.playerIndex !in legDarts.indices) continue
            legDarts[t.playerIndex] += t.darts.size
            if (t.checkout) {
                val d = legDarts[t.playerIndex]
                if (d > 0 && (best[t.playerIndex] == 0 || d < best[t.playerIndex])) best[t.playerIndex] = d
                for (k in legDarts.indices) legDarts[k] = 0
            }
        }
        return best.toList()
    }

    /** Aggregated career numbers for players from finished matches (kept for compatibility). */
    fun aggregate(perMatch: List<Pair<String, PlayerStats>>): Map<String, PlayerStats> {
        val byName = perMatch.groupBy({ it.first }, { it.second })
        return byName.mapValues { (_, list) ->
            val darts = list.sumOf { it.dartsThrown }
            val scored = list.sumOf { it.scored }
            val fnDarts = list.sumOf { it.firstNineDarts }
            val fnPoints = list.sumOf { it.firstNinePoints }
            val ca = list.sumOf { it.checkoutAttempts }
            val co = list.sumOf { it.checkouts }
            val da = list.sumOf { it.doubleAttempts }
            val dh = list.sumOf { it.doubleHits }
            val dist = List(9) { k -> list.sumOf { it.distribution.getOrElse(k) { 0 } } }
            PlayerStats(
                playerIndex = -1,
                name = list.first().name,
                dartsThrown = darts,
                scored = scored,
                average = if (darts > 0) scored * 3.0 / darts else 0.0,
                highestCheckout = list.maxOfOrNull { it.highestCheckout } ?: 0,
                checkouts = co,
                count100Plus = list.sumOf { it.count100Plus },
                count140Plus = list.sumOf { it.count140Plus },
                count180s = list.sumOf { it.count180s },
                bulls = list.sumOf { it.bulls },
                marksPerRound = if (darts > 0) list.sumOf { it.marksPerRound * it.dartsThrown } * 3.0 / darts else 0.0,
                targetsHit = list.maxOfOrNull { it.targetsHit } ?: 0,
                turns = list.sumOf { it.turns },
                firstNinePoints = fnPoints, firstNineDarts = fnDarts,
                firstNineAverage = if (fnDarts > 0) fnPoints * 3.0 / fnDarts else 0.0,
                checkoutAttempts = ca, checkoutPercent = if (ca > 0) co * 100.0 / ca else 0.0,
                doubleAttempts = da, doubleHits = dh, doubleAccuracy = if (da > 0) dh * 100.0 / da else 0.0,
                distribution = dist,
                legsWon = list.sumOf { it.legsWon }, setsWon = list.sumOf { it.setsWon },
                practiceHits = list.sumOf { it.practiceHits }, practiceAttempts = list.sumOf { it.practiceAttempts },
                practiceAccuracy = if (list.sumOf { it.practiceAttempts } > 0) list.sumOf { it.practiceHits } * 100.0 / list.sumOf { it.practiceAttempts } else 0.0,
                won = list.any { it.won }
            )
        }
    }
}
