package com.playchess2earn.chess.rating

import com.playchess2earn.chess.rating.dto.RatingHistoryPointDto
import com.playchess2earn.chess.rating.dto.UserRatingDto
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController


@RestController
@RequestMapping("/user/{userId}")
class RatingController(
    private val ratingQueryService: RatingQueryService,
) {
    @GetMapping("/ratings")
    fun ratings(@PathVariable userId: Long): List<UserRatingDto> =
        ratingQueryService.getRatings(userId)

    @GetMapping("/rating-history")
    fun history(
        @PathVariable userId: Long,
        @RequestParam variant: GameVariant,
        @RequestParam speed: Speed,
    ): List<RatingHistoryPointDto> =
        ratingQueryService.getHistory(userId, variant, speed)
}
