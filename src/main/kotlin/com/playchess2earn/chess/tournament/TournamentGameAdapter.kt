package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.game.TournamentPort
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * The `tournament` side of [TournamentPort].
 *
 * Fail-soft on purpose, like every other adapter here: a bug in arena scoring
 * must not be able to break a game's own finish path, which is where the
 * players' rating and their stake are settled. Anything swallowed is picked
 * back up by `TournamentSchedule.sweepStale`, which reconciles boards whose
 * game is terminal but whose pairing never closed.
 *
 * A game that was never a tournament pairing falls straight through — the
 * lookup misses and nothing happens.
 */
@Component
class TournamentGameAdapter(
    private val resultService: TournamentResultService,
) : TournamentPort {
    override fun recordGameFinished(
        gameId: String,
        winnerUserId: Long?,
        isVoid: Boolean,
        absentUserId: Long?,
    ) {
        try {
            resultService.record(gameId, winnerUserId, isVoid, absentUserId)
        } catch (e: Exception) {
            log.warn("Failed to score tournament game {}: {}", gameId, e.message)
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(TournamentGameAdapter::class.java)
    }
}
