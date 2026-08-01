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
    /** Per-game integer rating change for each side of a finished rated game. */
    data class Settlement(
        val whiteDelta: Int,
        val blackDelta: Int,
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

        return Settlement(whiteDelta, blackDelta)
    }

    /**
     * One-time onboarding seed: create the standard-variant (`CLASSIC`) rating rows
     * at the given per-speed values with maximum uncertainty (`rd = DEFAULT_RD`) and
     * default volatility, so the seed converges within a handful of games. Never
     * overwrites a category the player has already earned games in (`gamesCount > 0`)
     * — that bounds any sandbagging via a tanked fresh external account. Sets the
     * denormalized headline. The one-shot guard (onboarding not already completed)
     * is the caller's responsibility.
     */
    @Transactional
    fun seed(
        user: User,
        ratingsBySpeed: Map<Speed, Int>,
        headline: Int,
    ) {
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

        userService.updateHeadlineRating(user, headline)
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

        userService.updateHeadlineRating(user, headline.rating.roundToInt())
    }

    private fun UserRating.toGlicko(): Glicko2Rating = Glicko2Rating(rating, rd, volatility)
}
