package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.promotion.dto.AdminPromotionCampaignDto
import com.playchess2earn.chess.promotion.dto.PromotionCampaignRequest
import com.playchess2earn.chess.promotion.dto.PromotionStatsDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The promotions engine's admin side (EG-815). ADMIN only, by the
 * wildcard `/admin/promotions` rule in `WebSecurityConfig` — `/admin` has no blanket
 * rule, and without that line any signed-in player could publish a campaign.
 */
@RestController
@RequestMapping("/admin/promotions")
class PromotionAdminController(
    private val adminService: PromotionAdminService,
    private val userService: UserService,
) {
    @GetMapping
    fun list(): List<AdminPromotionCampaignDto> = adminService.list()

    @GetMapping("/{campaignId}")
    fun get(
        @PathVariable campaignId: Long,
    ): AdminPromotionCampaignDto = adminService.get(campaignId)

    @PostMapping
    fun create(
        authentication: Authentication,
        @Valid @RequestBody request: PromotionCampaignRequest,
    ): AdminPromotionCampaignDto = adminService.create(request, userService.getAuthenticatedUser(authentication).id!!)

    @PutMapping("/{campaignId}")
    fun update(
        @PathVariable campaignId: Long,
        @Valid @RequestBody request: PromotionCampaignRequest,
    ): AdminPromotionCampaignDto = adminService.update(campaignId, request)

    @PostMapping("/{campaignId}/activate")
    fun activate(
        @PathVariable campaignId: Long,
    ): AdminPromotionCampaignDto = adminService.activate(campaignId)

    @PostMapping("/{campaignId}/close")
    fun close(
        @PathVariable campaignId: Long,
    ): AdminPromotionCampaignDto = adminService.close(campaignId)

    @GetMapping("/{campaignId}/stats")
    fun stats(
        @PathVariable campaignId: Long,
    ): PromotionStatsDto = adminService.stats(campaignId)
}
