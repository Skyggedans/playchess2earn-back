package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.rating.Glicko2
import com.playchess2earn.chess.rating.Glicko2Rating
import com.playchess2earn.chess.user.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

/**
 * Maintains the puzzle Glicko-2 ladder.
 *
 * The update is one-sided — [Glicko2.update] is explicitly not zero-sum, so a
 * player can be rated against a puzzle's own static rating without anything
 * happening to the puzzle. We consume the bank's CC0 ratings; we do not run
 * Lichess's crowd-calibration system.
 *
 * Writes only [PuzzleRating]/[PuzzleRatingHistory]. It never touches
 * `user_ratings` or `User.rating` — see `V44__puzzle_ratings.sql` for why that
 * separation is load-bearing.
 */
@Service
class PuzzleRatingService(
    private val ratingRepository: PuzzleRatingRepository,
    private val historyRepository: PuzzleRatingHistoryRepository,
    private val attemptRepository: PuzzleAttemptRepository,
) {
    /** The user's current puzzle rating, defaulting for a user who has none. */
    fun ratingOf(userId: Long): Int = (ratingRepository.findByUserId(userId)?.rating ?: Glicko2.DEFAULT_RATING).toInt()

    /**
     * [ratingOf] for many users in one query, keyed by user id. Every id asked
     * for is in the answer, defaulted the same way, so a caller need not handle
     * a missing key. An empty ask never reaches the database.
     */
    fun ratingsOf(userIds: Collection<Long>): Map<Long, Int> {
        if (userIds.isEmpty()) return emptyMap()

        val known = ratingRepository.findRatingsByUserIdIn(userIds).associate { it.userId to it.rating.toInt() }

        return userIds.associateWith { known[it] ?: Glicko2.DEFAULT_RATING.toInt() }
    }

    fun findOrNull(userId: Long): PuzzleRating? = ratingRepository.findByUserId(userId)

    /**
     * Applies one finished attempt to [user]'s ladder and returns the new rating,
     * or null when the attempt earns no rating at all.
     *
     * Nothing is rated when the solve was not clean (a wrong move or a hint), and
     * nothing is rated for a puzzle this user has attempted before — without that
     * second rule a known position could be farmed for rating by re-solving it.
     */
    @IgnorableReturnValue
    @Transactional
    fun applyAttempt(
        user: User,
        puzzle: Puzzle,
        attempt: PuzzleAttempt,
        sessionId: String,
    ): Double? {
        val userId = user.id ?: return null
        val puzzleId = puzzle.id ?: return null

        if (!isRatable(userId, puzzleId, attempt)) {
            return null
        }

        val now = Instant.now()
        val row = ratingRepository.findByUserId(userId) ?: PuzzleRating(user = user)

        val opponent =
            Glicko2Rating(
                rating = puzzle.rating.toDouble(),
                rd = puzzle.ratingDev.toDouble(),
                volatility = Glicko2.DEFAULT_VOLATILITY,
            )

        val inflated = Glicko2.inflate(row.toGlicko(), elapsedPeriods(row.lastPlayedAt, now))
        val score = if (attempt.result == PuzzleAttemptResult.SOLVED) 1.0 else 0.0
        val updated = Glicko2.update(inflated, opponent, score)

        ratingRepository.save(
            row.copy(
                rating = updated.rating,
                rd = updated.rd,
                volatility = updated.volatility,
                puzzlesCount = row.puzzlesCount + 1,
                peak = maxOf(row.peak, updated.rating),
                lastPlayedAt = now,
            ),
        )

        historyRepository.save(
            PuzzleRatingHistory(
                user = user,
                rating = updated.rating,
                rd = updated.rd,
                volatility = updated.volatility,
                sessionId = sessionId,
                puzzleId = puzzleId,
            ),
        )

        return updated.rating
    }

    /**
     * A hint or a wrong move means the player did not demonstrate the skill, so
     * the attempt scores points but no rating — this is what makes free hints
     * safe rather than a rating exploit.
     */
    private fun isRatable(
        userId: Long,
        puzzleId: Long,
        attempt: PuzzleAttempt,
    ): Boolean {
        if (attempt.result != PuzzleAttemptResult.SOLVED && attempt.result != PuzzleAttemptResult.FAILED) {
            return false
        }

        if (attempt.hintUsed) {
            return false
        }

        // The attempt being rated is already persisted, so exactly one row for
        // this pair means it is the first and only time the user saw this
        // puzzle. More than one means the selector's never-re-serve rule was
        // bypassed somehow, and re-rating a known position is a rating farm.
        return attemptRepository.countByUserIdAndPuzzleId(userId, puzzleId) == 1L
    }

    /** Whole days since the last rated puzzle — the Glicko-2 inactivity term. */
    private fun elapsedPeriods(
        lastPlayedAt: Instant?,
        now: Instant,
    ): Double {
        if (lastPlayedAt == null) {
            return 0.0
        }

        return Duration
            .between(lastPlayedAt, now)
            .toDays()
            .coerceAtLeast(0)
            .toDouble()
    }
}
