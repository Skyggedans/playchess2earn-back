package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.ProfileActivityDayDto
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The days strip under the profile's rating chart (EG-812).
 *
 * Public, like `/rating-history` and `/stats` beside it: it is drawn on a
 * stranger's profile too, and it only counts games that are already public —
 * no money, no opponents, just how many of each kind per day.
 */
@RestController
@RequestMapping("/user/{userId}")
class ProfileActivityController(
    private val profileActivityService: ProfileActivityService,
) {
    @GetMapping("/daily-activity")
    fun daily(
        @PathVariable userId: Long,
        @RequestParam(defaultValue = "30") days: Int,
        @RequestParam(required = false) variant: GameVariant?,
        @RequestParam(required = false) speed: Speed?,
    ): List<ProfileActivityDayDto> = profileActivityService.daily(userId, days, variant, speed)
}
