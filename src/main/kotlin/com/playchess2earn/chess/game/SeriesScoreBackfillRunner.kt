package com.playchess2earn.chess.game

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.cache.CacheManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Backfill of the series score for matches decided by resignation or
 * checkmate.
 *
 * From f8fc216 to b2cf112 those two endings computed the winner's increment
 * inside an `.also {}` and discarded it, while timeouts and forfeits counted —
 * so every match with such a round reads fewer wins than its rounds show. On
 * startup each candidate whose counters disagree with its round rows is raised
 * to what they prove, through a targeted update that leaves `updatedAt`
 * (history's played-at date) alone; the match's cached frame is dropped too,
 * or the next SUBSCRIBE would serve the old figure.
 *
 * Raised, never lowered: round rows exist since V2 (2026-05-28), and a match
 * from before has one seeded row carrying its final result only — a series
 * stored 2 – 1 with one row saying WHITE is not miscounted, its record is
 * incomplete. The bug only ever undercounted, so a repair that lowers a
 * counter is wrong by construction.
 *
 * Idempotent: a match that already counts right is not touched.
 */
@Component
class SeriesScoreBackfillRunner(
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val cacheManager: CacheManager,
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(SeriesScoreBackfillRunner::class.java)

    @Transactional
    override fun run(args: ApplicationArguments) {
        val gameIds = gameRepository.findMiscountedSeriesScore(GameStatus.FINISHED)

        if (gameIds.isEmpty()) {
            return
        }

        var raised = 0

        for (gameId in gameIds) {
            val game = gameRepository.findById(gameId).orElse(null) ?: continue

            val decided =
                gameRoundRepository
                    .findAllByGameIdOrderByNumberAsc(gameId)
                    .filter { it.status in GameStatus.FINISHED }

            val white = maxOf(game.whitePlayerScore, decided.count { it.winnerSide == GameSide.WHITE })
            val black = maxOf(game.blackPlayerScore, decided.count { it.winnerSide == GameSide.BLACK })

            if (white == game.whitePlayerScore && black == game.blackPlayerScore) continue

            gameRepository.updateSeriesScore(gameId, white = white, black = black)
            cacheManager.getCache(CACHE_GAMES)?.evict(gameId)
            raised++
        }

        log.info("Series score backfill: {} candidate(s), {} raised from their rounds", gameIds.size, raised)
    }

    private companion object {
        const val CACHE_GAMES = "games_cache"
    }
}
