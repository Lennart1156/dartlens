package dev.dartlens.app.data

import dev.dartlens.core.game.RecordedMatch
import dev.dartlens.core.game.RecordedThrow
import dev.dartlens.core.game.StatsEngine
import dev.dartlens.core.game.StatsFilter
import dev.dartlens.core.geometry.Segment

/** Builds stats input from the database rows. Stats are always replayed from recorded throws. */
object StatsRepository {

    fun recordedMatches(games: List<GameEntity>, throws: List<ThrowEntity>): List<RecordedMatch> {
        val byGame = throws.groupBy { it.gameId }
        return games.map { g ->
            val cfg = GameConfigs.fromEntity(g)
            val ts = byGame[g.id].orEmpty().sortedBy { it.id }
            RecordedMatch(
                id = g.id,
                config = cfg,
                modeName = cfg.mode.name,
                throws = ts.map { t ->
                    RecordedThrow(
                        segment = Segment.fromLabel(t.segmentLabel) ?: Segment.MISS,
                        source = t.source,
                        confidence = t.confidence,
                        boardXmm = t.boardXmm,
                        boardYmm = t.boardYmm,
                        timestampMs = t.createdAtMs,
                        originalLabel = t.originalLabel,
                        autoAccepted = t.autoAccepted,
                        recovered = t.recovered
                    )
                },
                finished = g.finished,
                createdAtMs = g.createdAtMs
            )
        }
    }

    fun fromDb(games: List<GameEntity>, throws: List<ThrowEntity>): List<RecordedMatch> = recordedMatches(games, throws)

    fun filter(matches: List<RecordedMatch>, fromMs: Long?, toMs: Long?, mode: String?, player: String?, matchId: Long?): Pair<StatsFilter, List<RecordedMatch>> {
        val m = mode?.let { runCatching { dev.dartlens.core.game.GameMode.valueOf(it.uppercase()) }.getOrNull() }
        val f = StatsFilter(fromMs = fromMs, toMs = toMs, mode = m, player = player?.takeIf { it.isNotBlank() }, matchId = matchId)
        return f to StatsEngine.filterMatches(matches, f)
    }
}
