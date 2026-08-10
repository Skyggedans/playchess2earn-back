package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.MatchmakingPoolStatsDto
import com.playchess2earn.chess.lobby.dto.MatchmakingSearchDto
import com.playchess2earn.chess.lobby.dto.MatchmakingStateDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The pre-game flow's REST surface.
 *
 * Every endpoint answers with the caller's whole [MatchmakingStateDto] rather
 * than a fragment, so the client renders one thing and can never assemble a
 * state the server did not send. The same object arrives unprompted on
 * `/topic/user/{id}/matchmaking` when the other side acts.
 *
 * Authenticated by the security config's catch-all — there is no anonymous
 * matchmaking, since every path through it ends in a staked game.
 */
@RestController
@RequestMapping("/matchmaking")
class MatchmakingController(
    private val userService: UserService,
    private val matchmakingService: MatchmakingService,
) {
    /** Where the caller stands. How a reloaded page rejoins its own search. */
    @GetMapping
    fun current(authentication: Authentication): MatchmakingStateDto =
        matchmakingService.currentState(userService.getAuthenticatedUser(authentication))

    @PostMapping
    fun startSearch(
        authentication: Authentication,
        @RequestBody search: @Valid MatchmakingSearchDto,
    ): MatchmakingStateDto = matchmakingService.startSearch(userService.getAuthenticatedUser(authentication), search)

    @DeleteMapping
    fun cancelSearch(authentication: Authentication): MatchmakingStateDto =
        matchmakingService.cancelSearch(userService.getAuthenticatedUser(authentication))

    @PutMapping("/{pairingId}/accept")
    fun accept(
        authentication: Authentication,
        @PathVariable pairingId: String,
    ): MatchmakingStateDto = matchmakingService.accept(userService.getAuthenticatedUser(authentication), pairingId)

    @PutMapping("/{pairingId}/decline")
    fun decline(
        authentication: Authentication,
        @PathVariable pairingId: String,
    ): MatchmakingStateDto = matchmakingService.decline(userService.getAuthenticatedUser(authentication), pairingId)

    /**
     * Liquidity of one pool. Separate from [startSearch] so the create-game form
     * can show "N searching at this stake" before the player commits to anything.
     */
    @PostMapping("/pool")
    fun poolStats(
        @RequestBody search: @Valid MatchmakingSearchDto,
    ): MatchmakingPoolStatsDto = matchmakingService.poolStats(search)
}
