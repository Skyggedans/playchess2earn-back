package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.BrandDto
import com.playchess2earn.chess.sponsor.dto.SponsorPendingBrandDto
import com.playchess2earn.chess.sponsor.dto.SponsorQuizDto
import com.playchess2earn.chess.sponsor.dto.SponsorQuizRejectDto
import com.playchess2earn.chess.sponsor.dto.SponsorRejectDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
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
 * is listed individually — so every method here needs its own ADMIN entry
 * there, or it falls through to the plain `authenticated` catch-all and any
 * signed-in player can approve a brand's copy.
 */
@RestController
@RequestMapping("/admin/sponsors")
class SponsorAdminController(
    private val sponsorService: SponsorService,
    private val quizService: SponsorQuizService,
    private val userService: UserService,
) {
    /** Every brand waiting for review, the one that has waited longest first. */
    @GetMapping("/pending")
    fun pendingBrands(): List<SponsorPendingBrandDto> = sponsorService.pendingBrands()

    @PostMapping("/{slug}/verify")
    fun verify(authentication: Authentication, @PathVariable slug: String): BrandDto =
        sponsorService.verify(slug, authentication.userId())

    @PostMapping("/{slug}/reject")
    fun reject(
        authentication: Authentication,
        @PathVariable slug: String,
        @Valid @RequestBody dto: SponsorRejectDto,
    ): BrandDto = sponsorService.reject(slug, authentication.userId(), dto.reason)

    /**
     * Every quiz waiting to be read.
     *
     * This endpoint is the whole moderation queue. It does not create anybody
     * to read it — what it does is make the backlog visible, and an unread quiz
     * never serves and never launches, so the absence of a reviewer is a
     * blocked campaign rather than a surprise on somebody's screen.
     */
    @GetMapping("/quizzes/pending")
    fun pendingQuizzes(): List<SponsorQuizDto> = quizService.pending()

    @PostMapping("/quizzes/{missionId}/approve")
    fun approveQuiz(authentication: Authentication, @PathVariable missionId: Long): SponsorQuizDto =
        quizService.approve(missionId, authentication.userId())

    @PostMapping("/quizzes/{missionId}/reject")
    fun rejectQuiz(
        authentication: Authentication,
        @PathVariable missionId: Long,
        @Valid @RequestBody dto: SponsorQuizRejectDto,
    ): SponsorQuizDto = quizService.reject(missionId, authentication.userId(), dto.note)

    private fun Authentication.userId(): Long =
        userService.getAuthenticatedUser(this).id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
}
