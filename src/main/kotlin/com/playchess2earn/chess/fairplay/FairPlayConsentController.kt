package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.fairplay.dto.FairPlayConsentDto
import com.playchess2earn.chess.fairplay.dto.FairPlayConsentRequestDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.util.ClientIpUtil
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * A player's own fair-play consent (EG-825). Every route is behind the
 * authenticated catch-all in `WebSecurityConfig`: there is no guest consent.
 */
@RestController
@RequestMapping("/fair-play/consent")
class FairPlayConsentController(
    private val consentService: FairPlayConsentService,
) {
    @GetMapping("/@me")
    fun mine(authentication: Authentication): FairPlayConsentDto = consentService.current(userId(authentication))

    @PostMapping
    fun grant(
        authentication: Authentication,
        @Valid @RequestBody dto: FairPlayConsentRequestDto,
        request: HttpServletRequest,
    ): FairPlayConsentDto =
        consentService.grant(
            userId = userId(authentication),
            scope = dto.scope,
            version = dto.version,
            ip = ClientIpUtil.resolve(request),
            userAgent = request.getHeader("User-Agent"),
        )

    @DeleteMapping("/{scope}")
    fun revoke(
        authentication: Authentication,
        @PathVariable scope: FairPlayConsentScope,
    ): FairPlayConsentDto = consentService.revoke(userId(authentication), scope)

    private fun userId(authentication: Authentication): Long =
        (authentication.principal as? UserPrincipal)?.id
            ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Unknown user")
}
