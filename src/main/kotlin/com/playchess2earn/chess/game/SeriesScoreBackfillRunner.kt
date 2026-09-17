package com.playchess2earn.chess.game

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.cache.CacheManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * One-time backfill of the series score for matches decided by resignation or
 * checkmate.
 *
 * From f8fc216 to b2cf112 those two endings computed the winner's increment
 * inside an `.also {}` and discarded it, while timeouts and forfeits counted —
 * so every match with such a round reads fewer wins than its rounds show. The
 * round rows are the record; on startup each match whose counters disagree
 * with them is rewritten to what they say, through a targeted update that
 * leaves `updatedAt` (history's played-at date) alone. The match's cached
 * frame is dropped too, or the next SUBSCRIBE would serve the old figure.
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
        val games = gameRepository.findMiscountedSeriesScore(GameStatus.FINISHED)

        if (games.isEmpty()) {
            return
        }

        for (game in games) {
            val decided =
                gameRoundRepository
                    .findAllByGameIdOrderByNumberAsc(game.id)
                    .filter { it.status in GameStatus.FINISHED }

            gameRepository.updateSeriesScore(
                game.id,
                white = decided.count { it.winnerSide == GameSide.WHITE },
                black = decided.count { it.winnerSide == GameSide.BLACK },
            )
            cacheManager.getCache(GAMES_CACHE)?.evict(game.id)
        }

        log.info("Series score backfill: recounted {} match(es) from their rounds", games.size)
    }

    private companion object {
        const val GAMES_CACHE = "games_cache"
    }
}
