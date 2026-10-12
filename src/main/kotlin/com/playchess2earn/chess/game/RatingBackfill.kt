package com.playchess2earn.chess.game

import com.playchess2earn.chess.backfill.Backfill
import com.playchess2earn.chess.backfill.Change
import com.playchess2earn.chess.backfill.Plan
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Component
import java.time.Instant
import kotlin.math.roundToInt

/**
 * One-time Glicko-2 history backfill: when no rating history exists yet,
 * every round live play rated is replayed through the rating engine in the
 * order it was played, so existing players get real per-category ratings and
 * history curves — the live path only records games played after the
 * Glicko-2 rollout.
 *
 * It replays what live play rates, as live play rates it (EG-502): each
 * decided round of a rated game on its own, in that round's seats, with that
 * round's result, dated when it ended
 * ([GameRoundRepository.findRatedInPlayOrder]) — never the `games` row, which
 * holds one series as its last round in the seats the lobby has now. A round
 * a standing fair-play verdict annulled is left out: live play can only
 * credit its victim's points back (`RatingService.adjust`), the replay can
 * take it out exactly. Each player starts where live play started them, from
 * what `user_ratings` holds on an empty history — an onboarding import
 * (`RatingService.seed`, which writes no history) or nothing.
 *
 * Guarded on an empty `rating_history`, so it plans nothing on every boot but
 * the first (a failed run rolls back and is planned again next boot), and
 * never on a database that has rated a game. The plan names every player the
 * replay touches with their ratings before it; the applied changes carry
 * their ratings after — the replay itself runs in the one transaction the
 * orchestrator gives it, so each round sees the ratings the earlier ones
 * produced.
 */
@Component
class RatingBackfill(
    private val gameRoundRepository: GameRoundRepository,
    private val userRepository: UserRepository,
    private val ratingService: RatingService,
    private val ratingHistoryRepository: RatingHistoryRepository,
    private val userRatingRepository: UserRatingRepository,
) : Backfill {
    override val name = "ratinghistory"

    override fun plan(): Plan {
        if (ratingHistoryRepository.count() > 0L) return Plan.NOTHING

        val rounds = replayable()

        if (rounds.isEmpty()) return Plan.NOTHING

        return Plan(
            changes = playerIdsOf(rounds).map { Change(key = keyOf(it), before = ratingsOf(it), after = emptyMap()) },
            examined = rounds.size,
        )
    }

    override fun apply(plan: Plan): List<Change> {
        // The plan was read in another transaction; a replica that booted in
        // between has replayed already. Checked again where the write happens.
        if (ratingHistoryRepository.count() > 0L) return emptyList()

        val rounds = replayable()
        val players = userRepository.findAllById(playerIdsOf(rounds)).associateBy { requireNotNull(it.id) }

        rounds.forEach { replay(it, players) }

        val replayed = players.keys.associateBy(::keyOf)

        return plan.changes.map { change -> change.copy(after = replayed[change.key]?.let(::ratingsOf) ?: emptyMap()) }
    }

    private fun replayable(): List<RatedRoundRow> = gameRoundRepository.findRatedInPlayOrder(GameStatus.FINISHED.map { it.name })

    private fun playerIdsOf(rounds: List<RatedRoundRow>): List<Long> =
        rounds.flatMap { listOf(it.whitePlayerId, it.blackPlayerId) }.distinct()

    private fun replay(
        round: RatedRoundRow,
        players: Map<Long, User>,
    ) {
        val white = players[round.whitePlayerId] ?: return
        val black = players[round.blackPlayerId] ?: return
        val category =
            SpeedClassifier.categoryOf(
                GameVariant.valueOf(round.variant),
                GameTimeLimit.valueOf(round.timeLimit),
                round.timeBase,
                round.timeIncrement,
            )
        val scoreWhite =
            when (round.winnerSide?.let(GameSide::valueOf)) {
                GameSide.WHITE -> 1.0
                GameSide.BLACK -> 0.0
                null -> 0.5
            }

        // The settled row is recorded into rating history by settleAt itself.
        val _ = ratingService.settleAt(white, black, category, scoreWhite, round.gameId, Instant.ofEpochMilli(round.playedAt))
    }

    private fun keyOf(userId: Long) = "user:$userId"

    private fun ratingsOf(userId: Long): Map<String, Any?> =
        userRatingRepository
            .findAllByUserId(userId)
            .associate { "${it.variant}/${it.speed}" to it.rating.roundToInt() }
}
