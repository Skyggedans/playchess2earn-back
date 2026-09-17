package com.playchess2earn.chess.friend

import com.playchess2earn.chess.friend.dto.FriendDto
import com.playchess2earn.chess.friend.dto.FriendRequestDto
import com.playchess2earn.chess.friend.dto.FriendStatusDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*


@RestController
@RequestMapping("/friends")
class FriendController(
    private val friendService: FriendService,
    private val userService: UserService,
) {
    /** A user's friends. Public; the signed-in viewer (if any) gets mutuals flagged. */
    @GetMapping("/{userId}")
    fun getFriends(
        @PathVariable userId: Long,
        authentication: Authentication?,
    ): List<FriendDto> = friendService.getFriends(userId, viewerId(authentication))

    @GetMapping("/me/requests")
    fun getRequests(authentication: Authentication): List<FriendRequestDto> =
        friendService.getIncomingRequests(userService.getAuthenticatedUser(authentication).id!!)

    /** The signed-in viewer's relationship to [userId] (NONE for anonymous). */
    @GetMapping("/{userId}/status")
    fun status(
        @PathVariable userId: Long,
        authentication: Authentication?,
    ): FriendStatusDto = FriendStatusDto(friendService.relationFor(viewerId(authentication), userId))

    @PostMapping("/{userId}")
    fun sendRequest(@PathVariable userId: Long, authentication: Authentication) {
        friendService.sendRequest(userService.getAuthenticatedUser(authentication), userId)
    }

    @PostMapping("/{userId}/accept")
    fun accept(@PathVariable userId: Long, authentication: Authentication) {
        // false only when a concurrent accept already resolved it; the endpoint is idempotent.
        val _ = friendService.accept(userService.getAuthenticatedUser(authentication), userId)
    }

    @PostMapping("/{userId}/decline")
    fun decline(@PathVariable userId: Long, authentication: Authentication) {
        friendService.decline(userService.getAuthenticatedUser(authentication), userId)
    }

    /** Withdraw a request the viewer sent and [userId] has not answered. */
    @DeleteMapping("/{userId}/request")
    fun cancelRequest(@PathVariable userId: Long, authentication: Authentication) {
        friendService.cancelRequest(userService.getAuthenticatedUser(authentication), userId)
    }

    @DeleteMapping("/{userId}")
    fun remove(@PathVariable userId: Long, authentication: Authentication) {
        friendService.remove(userService.getAuthenticatedUser(authentication), userId)
    }

    /** The signed-in user's id, or null for an anonymous request. */
    private fun viewerId(authentication: Authentication?): Long? {
        if (authentication == null || authentication.principal is String) {
            return null
        }

        return userService.getAuthenticatedUser(authentication).id
    }
}
