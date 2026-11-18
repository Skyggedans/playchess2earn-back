package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.tribunal.dto.AppealAttachmentDto
import com.playchess2earn.chess.tribunal.dto.AppealAttachmentsDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

/**
 * An appellant's files, on their own appeal (EG-783).
 *
 * Keyed by the APPEAL case's id, the `appealCaseId` the appeal state answers.
 * No security rule of its own: `anyRequest().authenticated()` covers it, and
 * who may touch which appeal is checked in [AppealAttachmentService] against
 * the appeal's own appellant — a URL rule could not express that.
 */
@RestController
@RequestMapping("/tribunal/appeals/{appealCaseId}/attachments")
class AppealAttachmentController(
    private val appealAttachmentService: AppealAttachmentService,
    private val userService: UserService,
) {
    @GetMapping
    fun list(
        authentication: Authentication,
        @PathVariable appealCaseId: Long,
    ): AppealAttachmentsDto = appealAttachmentService.list(appealCaseId, userService.getAuthenticatedUser(authentication))

    @PostMapping
    fun upload(
        authentication: Authentication,
        @PathVariable appealCaseId: Long,
        @RequestPart("file") file: MultipartFile,
    ): AppealAttachmentDto = appealAttachmentService.upload(appealCaseId, userService.getAuthenticatedUser(authentication), file)
}
