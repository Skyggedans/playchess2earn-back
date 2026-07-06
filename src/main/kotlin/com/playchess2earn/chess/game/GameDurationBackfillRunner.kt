package com.playchess2earn.chess.game

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional


/**
 * One-time backfill of [Game.durationMs] for games that ended before the
 * "spent playing" stat existed. On startup, computes each terminal game's
 * engaged play time from its stored move timestamps (see [GameDuration]) and
 * writes it back via a targeted update (leaving `updatedAt` untouched).
 *
 * Idempotent: only games whose durationMs is still null are processed, so
 * re-running — or resuming after a partial run — is safe.
 */
@Component
class GameDurationBackfillRunner(
    private val gameRepository: GameRepository,
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(GameDurationBackfillRunner::class.java)

    @Transactional
    override fun run(args: ApplicationArguments) {
        val games = gameRepository.findMissingDuration(GameStatus.ENDED)

        if (games.isEmpty()) {
            return
        }

        for (game in games) {
            gameRepository.updateDurationMs(game.id, GameDuration.engagedDurationMs(game.allMoves))
        }

        log.info("Game duration backfill: filled duration_ms for {} game(s)", games.size)
    }
}
