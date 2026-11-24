package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.promotion.dto.PromotionAttemptDto
import com.playchess2earn.chess.promotion.dto.PromotionDetailDto
import com.playchess2earn.chess.promotion.dto.PromotionProgressDto
import com.playchess2earn.chess.promotion.dto.PromotionStepResultDto
import com.playchess2earn.chess.promotion.dto.PromotionSummaryDto
import com.playchess2earn.chess.promotion.dto.StartAttemptRequest
import com.playchess2earn.chess.promotion.dto.StepRequest
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Promotions for players (EG-815). The list and a campaign's page are open to
 * guests — they are what makes someone sign up — and carry the caller's
 * progress once signed in. Everything that reads the caller's own standing or
 * draws is signed in through the catch-all `authenticated` rule.
 */
@RestController
@RequestMapping("/promotions")
class PromotionController(
    private val promotionService: PromotionService,
    private val userService: UserService,
) {
    @GetMapping
    fun live(authentication: Authentication?): List<PromotionSummaryDto> = promotionService.liveCampaigns(viewerId(authentication))

    @GetMapping("/{campaignId}")
    fun detail(
        authentication: Authentication?,
        @PathVariable campaignId: Long,
    ): PromotionDetailDto = promotionService.detail(campaignId, viewerId(authentication))

    @GetMapping("/{campaignId}/progress")
    fun progress(
        authentication: Authentication,
        @PathVariable campaignId: Long,
    ): PromotionProgressDto = promotionService.progress(campaignId, userService.getAuthenticatedUser(authentication).id!!)

    @PostMapping("/{campaignId}/attempts")
    fun start(
        authentication: Authentication,
        @PathVariable campaignId: Long,
        @Valid @RequestBody request: StartAttemptRequest,
    ): PromotionAttemptDto = promotionService.start(campaignId, userService.getAuthenticatedUser(authentication), request.clientAttemptId)

    @GetMapping("/{campaignId}/attempts/{attemptId}")
    fun attempt(
        authentication: Authentication,
        @PathVariable campaignId: Long,
        @PathVariable attemptId: Long,
    ): PromotionAttemptDto = promotionService.attempt(campaignId, attemptId, userService.getAuthenticatedUser(authentication).id!!)

    @PostMapping("/{campaignId}/attempts/{attemptId}/steps")
    fun step(
        authentication: Authentication,
        @PathVariable campaignId: Long,
        @PathVariable attemptId: Long,
        @Valid @RequestBody request: StepRequest,
    ): PromotionStepResultDto =
        promotionService.step(campaignId, attemptId, userService.getAuthenticatedUser(authentication), request.clientStepId)

    private fun viewerId(authentication: Authentication?): Long? = (authentication?.principal as? UserPrincipal)?.id
}
