package com.playchess2earn.chess.game

import com.playchess2earn.chess.backfill.Backfill
import com.playchess2earn.chess.backfill.Change
import com.playchess2earn.chess.backfill.Plan
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import com.playchess2earn.chess.user.User
import org.springframework.stereotype.Component
import java.math.BigDecimal
import kotlin.math.roundToInt

/**
 * One-time Glicko-2 history backfill: when no rating history exists yet,
 * every finished staked game is replayed in play order through the rating
 * engine, so existing players get real per-category ratings and history
 * curves — the live path only records games played after the Glicko-2 rollout.
 *
 * Guarded on an empty `rating_history`, so it plans nothing on every boot but
 * the first (a failed run rolls back and is planned again next boot). The
 * plan names every player the replay touches with their ratings before it;
 * the applied changes carry their ratings after — the replay itself runs in
 * the one transaction the orchestrator gives it, so each game sees the
 * ratings the earlier ones produced.
 */
@Component
class RatingBackfill(
    private val gameRepository: GameRepository,
    private val ratingService: RatingService,
    private val ratingHistoryRepository: RatingHistoryRepository,
    private val userRatingRepository: UserRatingRepository,
) : Backfill {
    override val name = "ratinghistory"

    override fun plan(): Plan {
        if (ratingHistoryRepository.count() > 0L) return Plan.NOTHING

        val games = replayable()

        if (games.isEmpty()) return Plan.NOTHING

        val players =
            games
                .flatMap { listOfNotNull(it.lobby.whitePlayer, it.lobby.blackPlayer) }
                .distinctBy { it.id }

        return Plan(
            changes = players.map { Change(key = keyOf(it), before = ratingsOf(it), after = emptyMap()) },
            examined = games.size,
        )
    }

    override fun apply(plan: Plan): List<Change> {
        // The plan was read in another transaction; a replica that booted in
        // between has replayed already. Checked again where the write happens.
        if (ratingHistoryRepository.count() > 0L) return emptyList()

        val games = replayable()
        val players = games.flatMap { listOfNotNull(it.lobby.whitePlayer, it.lobby.blackPlayer) }.associateBy { keyOf(it) }

        games.forEach(::replay)

        return plan.changes.map { change -> change.copy(after = players[change.key]?.let(::ratingsOf) ?: emptyMap()) }
    }

    /** Finished staked games between two persisted players, oldest first. */
    private fun replayable(): List<Game> =
        gameRepository.findRatedFinishedChronological(GameStatus.FINISHED).filter {
            it.lobby.bet > BigDecimal.ZERO && it.lobby.whitePlayer?.id != null && it.lobby.blackPlayer?.id != null
        }

    private fun replay(game: Game) {
        val lobby = game.lobby
        val white = lobby.whitePlayer ?: return
        val black = lobby.blackPlayer ?: return
        val playedAt = (game.updatedAt ?: game.createdAt)?.toInstant() ?: return
        val category = SpeedClassifier.categoryOf(lobby.variant, lobby.timeLimit, lobby.time, lobby.timeIncrement)
        val scoreWhite =
            when (game.winnerSide) {
                GameSide.WHITE -> 1.0
                GameSide.BLACK -> 0.0
                null -> 0.5
            }

        // The settled row is recorded into rating history by settleAt itself.
        val _ = ratingService.settleAt(white, black, category, scoreWhite, game.id, playedAt)
    }

    private fun keyOf(user: User) = "user:${user.id}"

    private fun ratingsOf(user: User): Map<String, Any?> =
        userRatingRepository
            .findAllByUserId(requireNotNull(user.id) { "a replayed player has no id" })
            .associate { "${it.variant}/${it.speed}" to it.rating.roundToInt() }
}
