package com.playchess2earn.chess.game

import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal


/**
 * One-time Glicko-2 history backfill. On startup, when no rating history exists
 * yet, replays every finished staked game in play order through the rating
 * engine so existing players get real per-category ratings and history curves —
 * the live path only records games played after the Glicko-2 rollout.
 *
 * Idempotent: guarded on an empty `rating_history`, so it runs exactly once (a
 * failed run rolls back and retries on the next boot). Runs in a single
 * transaction so each replayed game sees the ratings the earlier ones produced.
 */
@Component
class RatingBackfillRunner(
    private val gameRepository: GameRepository,
    private val ratingService: RatingService,
    private val ratingHistoryRepository: RatingHistoryRepository,
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(RatingBackfillRunner::class.java)

    @Transactional
    override fun run(args: ApplicationArguments) {
        if (ratingHistoryRepository.count() > 0L) {
            return
        }

        val games = gameRepository.findRatedFinishedChronological(GameStatus.FINISHED)

        if (games.isEmpty()) {
            return
        }

        var settled = 0

        for (game in games) {
            val lobby = game.lobby
            val white = lobby.whitePlayer
            val black = lobby.blackPlayer

            if (lobby.bet <= BigDecimal.ZERO || white?.id == null || black?.id == null) {
                continue
            }

            val playedAt = (game.updatedAt ?: game.createdAt)?.toInstant() ?: continue

            val category = SpeedClassifier.categoryOf(
                lobby.variant,
                lobby.timeLimit,
                lobby.time,
                lobby.timeIncrement,
            )

            val scoreWhite = when (game.winnerSide) {
                GameSide.WHITE -> 1.0
                GameSide.BLACK -> 0.0
                null -> 0.5
            }

            // The settled row is recorded into rating history by settleAt itself;
            // the runner only counts replays.
            val _ = ratingService.settleAt(white, black, category, scoreWhite, game.id, playedAt)
            settled++
        }

        log.info("Glicko-2 backfill: replayed {} rated game(s) into rating history", settled)
    }
}
