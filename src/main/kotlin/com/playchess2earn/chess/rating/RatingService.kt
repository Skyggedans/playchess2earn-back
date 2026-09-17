package com.playchess2earn.chess.rating

import com.playchess2earn.chess.shared.chess.GameCategory
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

@Service
class RatingService(
    private val userRatingRepository: UserRatingRepository,
    private val ratingHistoryRepository: RatingHistoryRepository,
    private val userService: UserService,
) {
    /**
     * Per-game integer rating change for each side of a finished rated game,
     * and the rating each side is left on.
     *
     * The "after" figures are returned rather than re-read because they cannot
     * be recovered later: Glicko-2 is path-dependent, so once the next game is
     * settled there is no way back to what this one produced.
     */
    data class Settlement(
        val whiteDelta: Int,
        val blackDelta: Int,
        val whiteAfter: Int,
        val blackAfter: Int,
    )

    /**
     * Runs a per-game Glicko-2 update for both players in [category] and persists
     * the new ratings + a history snapshot each. [scoreWhite] is 1.0 win / 0.5
     * draw / 0.0 loss from White's perspective. Joins the caller's transaction.
     */
    @Transactional
    fun settle(
        white: User,
        black: User,
        category: GameCategory,
        scoreWhite: Double,
        gameId: String,
    ): Settlement = settleAt(white, black, category, scoreWhite, gameId, Instant.now())

    /**
     * As [settle], but stamps the update at [at] instead of now — used by the
     * historical backfill so the RD inflation and rating_history timestamps
     * reflect when each game was actually played.
     */
    @Transactional
    fun settleAt(
        white: User,
        black: User,
        category: GameCategory,
        scoreWhite: Double,
        gameId: String,
        at: Instant,
    ): Settlement {
        val now = at
        val whiteRow = loadOrDefault(white, category)
        val blackRow = loadOrDefault(black, category)

        // Inflate each player's RD for inactivity, then update each side against
        // the opponent's pre-game (inflated) state so neither sees post-game data.
        val whitePre = Glicko2.inflate(whiteRow.toGlicko(), elapsedPeriods(whiteRow.lastPlayedAt, now))
        val blackPre = Glicko2.inflate(blackRow.toGlicko(), elapsedPeriods(blackRow.lastPlayedAt, now))

        val whiteNew = Glicko2.update(whitePre, blackPre, scoreWhite)
        val blackNew = Glicko2.update(blackPre, whitePre, 1.0 - scoreWhite)

        val whiteDelta = (whiteNew.rating - whiteRow.rating).roundToInt()
        val blackDelta = (blackNew.rating - blackRow.rating).roundToInt()

        persist(whiteRow, whiteNew, now, gameId)
        persist(blackRow, blackNew, now, gameId)

        refreshHeadline(white)
        refreshHeadline(black)

        return Settlement(
            whiteDelta = whiteDelta,
            blackDelta = blackDelta,
            whiteAfter = whiteNew.rating.roundToInt(),
            blackAfter = blackNew.rating.roundToInt(),
        )
    }

    /**
     * One-time onboarding seed: create the standard-variant (`CLASSIC`) rating rows
     * at the given per-speed values with maximum uncertainty (`rd = DEFAULT_RD`) and
     * default volatility, so the seed converges within a handful of games. Never
     * overwrites a category the player has already earned games in (`gamesCount > 0`)
     * — that bounds any sandbagging via a tanked fresh external account. Sets the
     * denormalized headline. The one-shot guard (onboarding not already completed)
     * is the caller's responsibility.
     *
     * Returns the user as saved with the headline in place. A caller that writes
     * the user again in the same flow must write THAT one: the copy it came in
     * with still carries the old rating, and merging it back would undo the seed.
     */
    @Transactional
    fun seed(
        user: User,
        ratingsBySpeed: Map<Speed, Int>,
        headline: Int,
    ): User {
        ratingsBySpeed.forEach { (speed, value) ->
            val existing = userRatingRepository.findByUserIdAndVariantAndSpeed(user.id!!, GameVariant.CLASSIC, speed)

            if (existing != null && existing.gamesCount > 0) {
                return@forEach
            }

            val seededRating = value.toDouble()

            val row =
                existing?.copy(
                    rating = seededRating,
                    rd = Glicko2.DEFAULT_RD,
                    volatility = Glicko2.DEFAULT_VOLATILITY,
                    peak = seededRating,
                    lowest = seededRating,
                ) ?: UserRating(
                    user = user,
                    variant = GameVariant.CLASSIC,
                    speed = speed,
                    rating = seededRating,
                    rd = Glicko2.DEFAULT_RD,
                    volatility = Glicko2.DEFAULT_VOLATILITY,
                    gamesCount = 0,
                    peak = seededRating,
                    lowest = seededRating,
                )

            userRatingRepository.save(row)
        }

        return userService.updateHeadlineRating(user, headline)
    }

    /**
     * Credits [points] back to a player's rating in one category.
     *
     * **This is a compensating adjustment, not an undo, and the difference is not
     * cosmetic.** [persist] is strictly forward-only and Glicko-2's volatility
     * update is path-dependent, so the only exact reversal of a game is a replay
     * of every game since — which would rewrite the ratings of everyone the player
     * has faced. So this moves the number and leaves the machinery alone: rd,
     * volatility, gamesCount, peak and lowest are all untouched.
     *
     * What that means, and what the copy must therefore say:
     *
     *  - The player's rating NUMBER is made whole; their rating HISTORY is not.
     *  - Their rd stays where the tainted game left it, so the rating is
     *    permanently a little less certain than it would have been.
     *  - `gamesCount` still counts that game. It must — the game happened.
     *  - Every rated game played AFTER the tainted one was computed against a
     *    wrong pre-game rating, and is not recomputed.
     *
     * Say "we credited back the points that game cost you". Never "your rating
     * has been corrected".
     *
     * A history row is appended under [reasonGameId] so the profile chart shows a
     * labelled correction rather than an unexplained step. That id is synthetic
     * and collides with nothing: [RatingHistory.gameId] is a plain non-unique
     * String.
     *
     * Returns the points actually applied — zero when the player has no rating
     * row in that category, which is a no-op rather than a failure.
     */
    @Transactional
    fun adjust(
        user: User,
        variant: GameVariant,
        speed: Speed,
        points: Int,
        reasonGameId: String,
    ): Int {
        if (points <= 0) return 0

        val row = userRatingRepository.findByUserIdAndVariantAndSpeed(user.id!!, variant, speed) ?: return 0
        val corrected = row.rating + points

        userRatingRepository.save(row.copy(rating = corrected))
        ratingHistoryRepository.save(
            RatingHistory(
                user = row.user,
                variant = row.variant,
                speed = row.speed,
                rating = corrected,
                rd = row.rd,
                volatility = row.volatility,
                gameId = reasonGameId,
            ),
        )
        refreshHeadline(user)

        return points
    }

    private fun loadOrDefault(
        user: User,
        category: GameCategory,
    ): UserRating =
        userRatingRepository.findByUserIdAndVariantAndSpeed(user.id!!, category.variant, category.speed)
            ?: UserRating(user = user, variant = category.variant, speed = category.speed)

    /** Whole days since the player's last game in this category (Glicko periods). */
    private fun elapsedPeriods(
        last: Instant?,
        now: Instant,
    ): Double =
        if (last == null) {
            0.0
        } else {
            (Duration.between(last, now).toHours() / 24.0).coerceAtLeast(0.0)
        }

    private fun persist(
        row: UserRating,
        new: Glicko2Rating,
        now: Instant,
        gameId: String,
    ) {
        val isFirst = row.gamesCount == 0

        val updated =
            row.copy(
                rating = new.rating,
                rd = new.rd,
                volatility = new.volatility,
                gamesCount = row.gamesCount + 1,
                peak = maxOf(row.peak, new.rating),
                lowest = if (isFirst) new.rating else minOf(row.lowest, new.rating),
                lastPlayedAt = now,
            )

        userRatingRepository.save(updated)
        ratingHistoryRepository.save(
            RatingHistory(
                user = row.user,
                variant = row.variant,
                speed = row.speed,
                rating = new.rating,
                rd = new.rd,
                volatility = new.volatility,
                gameId = gameId,
            ),
        )
    }

    /** Keep the denormalized headline `User.rating` == the most-played category. */
    private fun refreshHeadline(user: User) {
        val headline = userRatingRepository.findAllByUserId(user.id!!).maxByOrNull { it.gamesCount } ?: return

        // The saved User is not needed: nothing after this chains on it.
        val _ = userService.updateHeadlineRating(user, headline.rating.roundToInt())
    }

    private fun UserRating.toGlicko(): Glicko2Rating = Glicko2Rating(rating, rd, volatility)
}
