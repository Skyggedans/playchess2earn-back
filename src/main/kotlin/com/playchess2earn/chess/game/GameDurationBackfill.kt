package com.playchess2earn.chess.game

import com.playchess2earn.chess.backfill.Backfill
import com.playchess2earn.chess.backfill.Change
import com.playchess2earn.chess.backfill.Plan
import org.springframework.stereotype.Component

/**
 * Backfill of [Game.durationMs] for games that ended before the "spent
 * playing" stat existed: each terminal game's engaged play time from its
 * stored move timestamps (see [GameDuration]), written back by a targeted
 * update that leaves `updatedAt` alone.
 *
 * Idempotent: only games whose durationMs is still null are candidates, so a
 * re-run — or a resume after a partial one — plans nothing for the rest.
 */
@Component
class GameDurationBackfill(
    private val gameRepository: GameRepository,
) : Backfill {
    override val name = "gameduration"

    override fun plan(): Plan {
        val games = gameRepository.findMissingDuration(GameStatus.ENDED)

        return Plan(
            changes =
                games.map {
                    Change(
                        key = it.id,
                        before = mapOf(DURATION to null),
                        after = mapOf(DURATION to GameDuration.engagedDurationMs(it.allMoves)),
                    )
                },
            examined = games.size,
        )
    }

    override fun apply(plan: Plan): List<Change> =
        plan.changes.onEach { gameRepository.updateDurationMs(it.key, (it.after.getValue(DURATION) as Number).toLong()) }

    private companion object {
        const val DURATION = "durationMs"
    }
}
