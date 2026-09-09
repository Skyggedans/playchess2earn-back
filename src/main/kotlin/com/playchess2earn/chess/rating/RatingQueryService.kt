package com.playchess2earn.chess.rating

import com.playchess2earn.chess.rating.dto.RatingHistoryPointDto
import com.playchess2earn.chess.rating.dto.UserRatingDto
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.stereotype.Service
import kotlin.math.roundToInt


/** How many game ids go into one `in` list. */
private const val OPPONENT_CHUNK = 500

/** Read side for the profile rating card: current standings + history series. */
@Service
class RatingQueryService(
    private val userRatingRepository: UserRatingRepository,
    private val ratingHistoryRepository: RatingHistoryRepository,
) {
    fun getRatings(userId: Long): List<UserRatingDto> =
        userRatingRepository.findAllByUserId(userId).map { row ->
            UserRatingDto(
                variant = row.variant,
                speed = row.speed,
                rating = row.rating.roundToInt(),
                rd = row.rd.roundToInt(),
                volatility = row.volatility,
                gamesCount = row.gamesCount,
                peak = row.peak.roundToInt(),
                lowest = row.lowest.roundToInt(),
                lastPlayedAt = row.lastPlayedAt?.toEpochMilli(),
            )
        }

    /**
     * Mean opponent rating over [gameIds], as those opponents stood after each
     * of those games. Null when none of them was rated.
     *
     * Chunked because the caller passes a whole history and an unbounded `in`
     * list is a query nobody can plan.
     */
    fun averageOpponentRating(userId: Long, gameIds: Collection<String>): Int? {
        if (gameIds.isEmpty()) return null

        val summed = gameIds.chunked(OPPONENT_CHUNK).map { chunk ->
            ratingHistoryRepository.sumOpponentRatings(chunk, userId)
        }

        val count = summed.sumOf { it.count }

        if (count == 0L) return null

        return (summed.sumOf { it.total } / count).roundToInt()
    }

    fun getHistory(userId: Long, variant: GameVariant, speed: Speed): List<RatingHistoryPointDto> =
        ratingHistoryRepository
            .findAllByUserIdAndVariantAndSpeedOrderByCreatedAtAsc(userId, variant, speed)
            .map { point ->
                RatingHistoryPointDto(
                    rating = point.rating.roundToInt(),
                    rd = point.rd.roundToInt(),
                    createdAt = point.createdAt?.time ?: 0L,
                )
            }
}
