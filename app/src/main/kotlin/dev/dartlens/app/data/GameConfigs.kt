package dev.dartlens.app.data

import dev.dartlens.core.game.GameConfig
import dev.dartlens.core.game.GameMode
import dev.dartlens.core.game.PracticeDrill

/** Convert between stored game rows and the core game configuration. */
object GameConfigs {

    fun names(ge: GameEntity): List<String> =
        ge.playerNames.split("\u001F").filter { it.isNotEmpty() }.ifEmpty { listOf("Player 1") }

    fun fromEntity(ge: GameEntity): GameConfig {
        val mode = runCatching { GameMode.valueOf(ge.mode) }.getOrDefault(GameMode.X01_501)
        val names = names(ge).take(4)
        val start = if (mode == GameMode.X01_CUSTOM && ge.startScore !in 2..2000) 501 else ge.startScore
        return try {
            GameConfig(
                mode = mode, playerNames = names, doubleOut = ge.doubleOut,
                countUpRounds = ge.countUpRounds.coerceIn(1, 50), atcIncludeBull = ge.atcIncludeBull,
                startScore = start, doubleIn = ge.doubleIn, masterOut = ge.masterOut,
                legsToWin = ge.legsToWin.coerceIn(1, 9), setsToWin = ge.setsToWin.coerceIn(1, 9),
                practiceDrill = PracticeDrill.parse(ge.practiceDrill), practiceTarget = ge.practiceTarget,
                practiceRounds = ge.practiceRounds.coerceIn(1, 50), practiceSeed = ge.practiceSeed,
                bobIncludesBull = ge.bobIncludesBull, botPlayer = ge.botPlayer, botAverage = ge.botAverage
            )
        } catch (e: Exception) {
            // A damaged or partial row must never crash the app: fall back to a safe default for the mode.
            val safeMode = if (mode.isX01 || mode.isPractice) mode else GameMode.X01_501
            GameConfig(
                mode = safeMode, playerNames = names,
                doubleOut = if (safeMode.isX01) ge.doubleOut else true,
                countUpRounds = ge.countUpRounds.coerceIn(1, 50), atcIncludeBull = ge.atcIncludeBull,
                startScore = if (safeMode == GameMode.X01_CUSTOM && ge.startScore !in 2..2000) 501 else ge.startScore,
                doubleIn = ge.doubleIn && !ge.masterOut, masterOut = safeMode.isX01 && ge.masterOut,
                legsToWin = ge.legsToWin.coerceIn(1, 9), setsToWin = ge.setsToWin.coerceIn(1, 9),
                practiceDrill = PracticeDrill.parse(ge.practiceDrill), practiceTarget = ge.practiceTarget,
                practiceRounds = ge.practiceRounds.coerceIn(1, 50), practiceSeed = ge.practiceSeed,
                bobIncludesBull = ge.bobIncludesBull
            )
        }
    }

    fun entity(cfg: GameConfig, createdAtMs: Long, finished: Boolean = false): GameEntity = GameEntity(
        mode = cfg.mode.name,
        playerNames = cfg.playerNames.joinToString("\u001F"),
        doubleOut = cfg.doubleOut,
        countUpRounds = cfg.countUpRounds,
        atcIncludeBull = cfg.atcIncludeBull,
        createdAtMs = createdAtMs,
        finished = finished,
        startScore = cfg.startScore,
        doubleIn = cfg.doubleIn,
        masterOut = cfg.masterOut,
        legsToWin = cfg.legsToWin,
        setsToWin = cfg.setsToWin,
        practiceDrill = cfg.practiceDrill.name,
        practiceTarget = cfg.practiceTarget,
        practiceRounds = cfg.practiceRounds,
        practiceSeed = cfg.practiceSeed,
        bobIncludesBull = cfg.bobIncludesBull,
        botPlayer = cfg.botPlayer,
        botAverage = cfg.botAverage,
        updatedAtMs = createdAtMs
    )
}
