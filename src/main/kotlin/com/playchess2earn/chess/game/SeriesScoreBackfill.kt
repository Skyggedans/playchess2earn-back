package com.playchess2earn.chess.game

import com.playchess2earn.chess.backfill.Backfill
import com.playchess2earn.chess.backfill.Change
import com.playchess2earn.chess.backfill.Plan
import org.springframework.cache.CacheManager
import org.springframework.stereotype.Component

/**
 * Backfill of the series score for matches decided by resignation or
 * checkmate.
 *
 * From f8fc216 to b2cf112 those two endings computed the winner's increment
 * inside an `.also {}` and discarded it, while timeouts and forfeits counted —
 * so every match with such a round reads fewer wins than its rounds show. Each
 * candidate whose counters disagree with its round rows is raised to what they
 * prove, through a targeted update that leaves `updatedAt` (history's
 * played-at date) alone; the match's cached frame is dropped too, or the next
 * SUBSCRIBE would serve the old figure.
 *
 * Raised, never lowered: round rows exist since V2 (2026-05-28), and a match
 * from before has one seeded row carrying its final result only — a series
 * stored 2 – 1 with one row saying WHITE is not miscounted, its record is
 * incomplete. The bug only ever undercounted, so a repair that lowers a
 * counter is wrong by construction.
 *
 * Idempotent: a match that already counts right is not in the plan.
 */
@Component
class SeriesScoreBackfill(
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val cacheManager: CacheManager,
) : Backfill {
    override val name = "seriesscore"

    override fun plan(): Plan {
        val gameIds = gameRepository.findMiscountedSeriesScore(GameStatus.FINISHED)
        val changes =
            gameIds.mapNotNull { gameId ->
                val game = gameRepository.findById(gameId).orElse(null) ?: return@mapNotNull null
                val decided =
                    gameRoundRepository
                        .findAllByGameIdOrderByNumberAsc(gameId)
                        .filter { it.status in GameStatus.FINISHED }
                val white = maxOf(game.whitePlayerScore, decided.count { it.winnerSide == GameSide.WHITE })
                val black = maxOf(game.blackPlayerScore, decided.count { it.winnerSide == GameSide.BLACK })

                if (white == game.whitePlayerScore && black == game.blackPlayerScore) {
                    null
                } else {
                    Change(
                        key = gameId,
                        before = mapOf(WHITE to game.whitePlayerScore, BLACK to game.blackPlayerScore),
                        after = mapOf(WHITE to white, BLACK to black),
                    )
                }
            }

        return Plan(changes, gameIds.size)
    }

    override fun apply(plan: Plan): List<Change> =
        plan.changes.onEach {
            gameRepository.updateSeriesScore(it.key, white = it.after.getValue(WHITE) as Int, black = it.after.getValue(BLACK) as Int)
            cacheManager.getCache(CACHE_GAMES)?.evict(it.key)
        }

    private companion object {
        const val CACHE_GAMES = "games_cache"
        const val WHITE = "white"
        const val BLACK = "black"
    }
}
