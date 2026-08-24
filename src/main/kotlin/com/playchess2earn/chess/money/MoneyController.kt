package com.playchess2earn.chess.money

import com.playchess2earn.chess.money.dto.UserEarningsDto
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The money module's own slice of `/user/{userId}` — `TrophyController` and
 * `ReputationController`'s shape.
 *
 * The route hangs off `user` but the code cannot: `money -> user` already
 * exists, so a `/user/{id}/earnings` handler inside the `user` module would be
 * a Modulith cycle.
 */
@RestController
@RequestMapping("/user/{userId}")
class MoneyController(
    private val earningsQueryService: EarningsQueryService,
) {
    /**
     * Public, like every other `/user/{userId}` read: it is one aggregate with
     * no per-transaction detail, no balance and no addresses, and it is
     * strictly less disclosing than `/reputation/events` and
     * `/game/history/{userId}`, both of which are already open.
     */
    @GetMapping("/earnings")
    fun earnings(@PathVariable userId: Long): UserEarningsDto = earningsQueryService.lifetimeWinnings(userId)
}
