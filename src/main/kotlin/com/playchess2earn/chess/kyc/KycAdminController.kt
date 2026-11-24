package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.kyc.dto.KycAdminDto
import com.playchess2earn.chess.kyc.dto.KycApproveDto
import com.playchess2earn.chess.kyc.dto.KycDocumentUrlDto
import com.playchess2earn.chess.kyc.dto.KycRejectDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The review queue. Authorised by the ADMIN-authority URL rule in
 * WebSecurityConfig, the same as /admin/withdrawals.
 *
 * [document] mints one short-lived link at a time rather than putting URLs on
 * every row of [list]: a link to somebody's passport is a credential, and
 * issuing eight of them because a list was drawn is not the same act as opening
 * one. It answers JSON rather than redirecting, so the URL never lands in
 * browser history or a Referer header.
 */
@RestController
@RequestMapping("/admin/kyc")
class KycAdminController(
    private val kycService: KycService,
    private val kycRetentionService: KycRetentionService,
    private val userService: UserService,
) {
    @GetMapping
    fun list(
        @RequestParam(required = false) status: KycVerificationStatus?,
    ): List<KycAdminDto> = kycService.queue(status ?: KycVerificationStatus.PENDING)

    @GetMapping("/{id}/documents/{kind}")
    fun document(
        @PathVariable id: Long,
        @PathVariable kind: KycDocumentKind,
    ): KycDocumentUrlDto = kycService.documentUrl(id, kind)

    /** Approves with the document the reviewer read off the photograph (EG-844). */
    @PostMapping("/{id}/approve")
    fun approve(
        authentication: Authentication,
        @PathVariable id: Long,
        @Valid @RequestBody dto: KycApproveDto,
    ): KycAdminDto {
        val adminId = userService.getAuthenticatedUser(authentication).id!!

        return kycService.approve(id, adminId, dto)
    }

    /**
     * Destroys every document this account ever uploaded, now.
     *
     * So an erasure request can be honoured without waiting for the retention
     * window, and without waiting for the account to be closed. The decisions
     * survive — that record is the reason any of this was collected.
     */
    @DeleteMapping("/users/{userId}/documents")
    fun erase(@PathVariable userId: Long): Map<String, Int> =
        mapOf("purged" to kycRetentionService.eraseFor(userId))

    @PostMapping("/{id}/reject")
    fun reject(
        authentication: Authentication,
        @PathVariable id: Long,
        @Valid @RequestBody dto: KycRejectDto,
    ): KycAdminDto {
        val adminId = userService.getAuthenticatedUser(authentication).id!!

        return kycService.reject(id, adminId, dto)
    }
}
