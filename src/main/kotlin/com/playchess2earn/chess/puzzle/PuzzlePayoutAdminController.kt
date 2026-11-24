package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.puzzle.dto.PuzzlePayoutRefuseDto
import com.playchess2earn.chess.puzzle.dto.PuzzlePayoutReviewDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The admin side of the paid-puzzle payout review (EG-824): the queue, and an
 * approve or a refuse per payout. ADMIN only, through the `/admin/puzzle-payouts`
 * wildcard in `WebSecurityConfig` — never the Tribunal panel, made of players.
 */
@RestController
@RequestMapping("/admin/puzzle-payouts")
class PuzzlePayoutAdminController(
    private val reviewService: PuzzlePayoutReviewService,
) {
    @GetMapping
    fun queue(
        @RequestParam(defaultValue = "UNDER_REVIEW") status: PuzzlePayoutStatus,
    ): List<PuzzlePayoutReviewDto> = reviewService.queue(status)

    @PostMapping("/{reviewId}/approve")
    fun approve(
        authentication: Authentication,
        @PathVariable reviewId: Long,
    ): PuzzlePayoutReviewDto = reviewService.approve(reviewId, adminId(authentication))

    @PostMapping("/{reviewId}/refuse")
    fun refuse(
        authentication: Authentication,
        @PathVariable reviewId: Long,
        @Valid @RequestBody dto: PuzzlePayoutRefuseDto,
    ): PuzzlePayoutReviewDto = reviewService.refuse(reviewId, adminId(authentication), dto.reason)

    private fun adminId(authentication: Authentication): Long =
        (authentication.principal as? UserPrincipal)?.id
            ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Unknown user")
}
