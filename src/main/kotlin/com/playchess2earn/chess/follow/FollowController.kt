package com.playchess2earn.chess.follow

import com.playchess2earn.chess.follow.dto.FollowCountsDto
import com.playchess2earn.chess.follow.dto.FollowedUserDto
import com.playchess2earn.chess.follow.dto.FollowStatusDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*


@RestController
@RequestMapping("/follows")
class FollowController(
    private val followService: FollowService,
    private val userService: UserService,
) {
    /** Follower / following counts for [userId] (public). */
    @GetMapping("/{userId}/count")
    fun count(@PathVariable userId: Long): FollowCountsDto = FollowCountsDto(
        followers = followService.followersCount(userId),
        following = followService.followingCount(userId),
    )

    /** Whether the signed-in viewer follows [userId] (false for anonymous). */
    @GetMapping("/{userId}/status")
    fun status(
        @PathVariable userId: Long,
        authentication: Authentication?,
    ): FollowStatusDto = FollowStatusDto(followService.isFollowing(viewerId(authentication), userId))

    /**
     * Everyone the signed-in viewer follows.
     *
     * A literal `@me` rather than an id: this list is only ever the viewer's
     * own, and who someone else follows is not public.
     */
    @GetMapping("/@me/following")
    fun following(authentication: Authentication): List<FollowedUserDto> =
        followService.following(userService.getAuthenticatedUser(authentication).id!!)

    @PostMapping("/{userId}")
    fun follow(@PathVariable userId: Long, authentication: Authentication) {
        followService.follow(userService.getAuthenticatedUser(authentication), userId)
    }

    @DeleteMapping("/{userId}")
    fun unfollow(@PathVariable userId: Long, authentication: Authentication) {
        followService.unfollow(userService.getAuthenticatedUser(authentication), userId)
    }

    /** The signed-in user's id, or null for an anonymous request. */
    private fun viewerId(authentication: Authentication?): Long? {
        if (authentication == null || authentication.principal is String) {
            return null
        }

        return userService.getAuthenticatedUser(authentication).id
    }
}
