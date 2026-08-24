package com.playchess2earn.chess.activity

import com.playchess2earn.chess.activity.dto.ActivityEventDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The activity module's slice of `/user/{userId}`, alongside `trophies`,
 * `reputation` and `earnings`.
 */
@RestController
@RequestMapping("/user/{userId}")
class ActivityController(
    private val activityQueryService: ActivityQueryService,
    private val userService: UserService,
) {
    /**
     * The URL is open and the decision is the service's — `TribunalQueryService.openCases`'
     * shape. A visitor and the owner get different rows from the same path,
     * which is exactly what a `permitAll` route with an optional
     * [Authentication] is for.
     */
    @GetMapping("/activity")
    fun activity(
        authentication: Authentication?,
        @PathVariable userId: Long,
        @RequestParam(required = false) before: Long?,
        @RequestParam(defaultValue = "20") limit: Int,
    ): List<ActivityEventDto> =
        activityQueryService.feed(
            userId = userId,
            viewerId = viewerId(authentication),
            before = before,
            limit = limit,
        )

    /**
     * Null for an anonymous caller, and for a transient String principal — the
     * same reading `PlayerController` takes, and for the same reason: neither
     * has an id to compare against.
     */
    private fun viewerId(authentication: Authentication?): Long? {
        if (authentication == null || authentication.principal is String) {
            return null
        }

        return userService.getAuthenticatedUser(authentication).id
    }
}
