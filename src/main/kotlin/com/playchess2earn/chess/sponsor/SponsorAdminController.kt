package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.BrandDto
import com.playchess2earn.chess.sponsor.dto.SponsorRejectDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Verifying a brand by hand.
 *
 * There is no KYB provider in this stack, so verification is a person reading
 * an application and deciding. The badge the public page then shows says
 * "Verified by PlayChess2Earn" rather than borrowing a word for an assurance
 * nobody performed.
 *
 * `/admin` has **no blanket rule** in `WebSecurityConfig` — each admin path
 * is listed individually — so both of these need their own ADMIN entry there.
 */
@RestController
@RequestMapping("/admin/sponsors")
class SponsorAdminController(
    private val sponsorService: SponsorService,
    private val userService: UserService,
) {
    @PostMapping("/{slug}/verify")
    fun verify(authentication: Authentication, @PathVariable slug: String): BrandDto =
        sponsorService.verify(slug, authentication.userId())

    @PostMapping("/{slug}/reject")
    fun reject(
        authentication: Authentication,
        @PathVariable slug: String,
        @Valid @RequestBody dto: SponsorRejectDto,
    ): BrandDto = sponsorService.reject(slug, authentication.userId(), dto.reason)

    private fun Authentication.userId(): Long =
        userService.getAuthenticatedUser(this).id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
}
