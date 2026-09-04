package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.GamePerformanceDto
import com.playchess2earn.chess.game.dto.PerformancePeriod
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The game module's slice of `/user/{userId}`, alongside `ratings`,
 * `earnings`, `activity`, `trophies` and `reputation`.
 *
 * The route hangs off `user`; the code cannot. `game -> user` already exists, so
 * a handler for this path inside the `user` module would close a Modulith cycle
 * — the same reading `MoneyController` documents for `/user/{id}/earnings`.
 *
 * Deliberately NOT `permitAll`, unlike its neighbours: this aggregates the same
 * per-game money figures `/game/history/{userId}` already gates, and a net-profit
 * curve is not a public statistic the way a rating is.
 */
@RestController
@RequestMapping("/user/{userId}")
class GamePerformanceController(
    private val gamePerformanceService: GamePerformanceService,
) {
    @GetMapping("/performance")
    fun performance(
        @PathVariable userId: Long,
        @RequestParam(defaultValue = "WEEK") period: PerformancePeriod,
    ): GamePerformanceDto = gamePerformanceService.performance(userId, period)
}
