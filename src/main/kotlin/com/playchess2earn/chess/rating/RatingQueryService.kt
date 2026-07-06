package com.playchess2earn.chess.rating

import com.playchess2earn.chess.rating.dto.RatingHistoryPointDto
import com.playchess2earn.chess.rating.dto.UserRatingDto
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.stereotype.Service
import kotlin.math.roundToInt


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
