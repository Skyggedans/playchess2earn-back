package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.tribunal.dto.AppealAttachmentUrlDto
import com.playchess2earn.chess.tribunal.dto.AppealAttachmentsDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * An appeal's files, for the admin reviewing it (EG-783). Authorised by the
 * ADMIN-authority wildcard rule under `/admin/tribunal` in WebSecurityConfig.
 *
 * [url] mints one short-lived link per request and answers it as JSON rather
 * than redirecting, so the URL never lands in browser history or a Referer
 * header — the same shape as the KYC document link.
 */
@RestController
@RequestMapping("/admin/tribunal/appeals/{appealCaseId}/attachments")
class AppealAttachmentAdminController(
    private val appealAttachmentService: AppealAttachmentService,
    private val userService: UserService,
) {
    @GetMapping
    fun list(
        authentication: Authentication,
        @PathVariable appealCaseId: Long,
    ): AppealAttachmentsDto = appealAttachmentService.list(appealCaseId, userService.getAuthenticatedUser(authentication))

    @GetMapping("/{attachmentId}/url")
    fun url(
        authentication: Authentication,
        @PathVariable appealCaseId: Long,
        @PathVariable attachmentId: Long,
    ): AppealAttachmentUrlDto =
        appealAttachmentService.downloadUrl(
            appealCaseId,
            attachmentId,
            userService.getAuthenticatedUser(authentication),
        )
}
