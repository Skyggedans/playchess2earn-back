package com.playchess2earn.chess.session

import com.playchess2earn.chess.session.dto.SessionDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationFilter
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController


/**
 * Active-sessions registry for the current user. Authenticated by default (only
 * the literal `/user/@me` is permit-all; sub-paths fall through to `authenticated`,
 * same as `/user/@me/devices`) — so the principal is always a [UserPrincipal].
 *
 * The user id is read straight from the principal rather than via `UserService`,
 * so the `session` module stays free of a dependency on the `user` module (which
 * itself depends on `session` for refresh-time rotation).
 */
@RestController
@RequestMapping("/user/@me/sessions")
class SessionController(
    private val sessionService: SessionService,
) {
    @GetMapping
    fun list(
        authentication: Authentication,
        @RequestAttribute(name = JwtAuthenticationFilter.CURRENT_SESSION_ID_ATTRIBUTE, required = false)
        currentSid: String?,
    ): List<SessionDto> = sessionService.list(currentUserId(authentication), currentSid)

    @DeleteMapping("/{id}")
    fun revoke(
        authentication: Authentication,
        @PathVariable id: String,
    ) = sessionService.revoke(currentUserId(authentication), id)

    private fun currentUserId(authentication: Authentication): Long =
        (authentication.principal as? UserPrincipal)?.id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
}
