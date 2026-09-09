package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.ProfileStatsDto
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The profile's detailed statistics panel.
 *
 * Public, like the rating card it sits under: the panel is drawn on a stranger's
 * profile too, and nothing in it is private — every figure is derived from games
 * that are already public.
 *
 * It lives in `game` rather than beside `/user/{userId}/ratings` in `rating`
 * because the aggregate reads games and lobby postings. `game` already depends
 * on `rating`; the other direction would close a cycle and take ModularityTests
 * — and with it the whole build — red.
 */
@RestController
@RequestMapping("/user/{userId}")
class ProfileStatsController(
    private val profileStatsService: ProfileStatsService,
) {
    /**
     * [variant] and [speed] are given together or not at all: with neither, the
     * figures are across every category.
     */
    @GetMapping("/stats")
    fun stats(
        @PathVariable userId: Long,
        @RequestParam(required = false) variant: GameVariant?,
        @RequestParam(required = false) speed: Speed?,
    ): ProfileStatsDto = profileStatsService.statsFor(userId, variant, speed)
}
