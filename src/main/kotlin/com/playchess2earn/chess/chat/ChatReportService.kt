package com.playchess2earn.chess.chat

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserService
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * Reporting a message to the Tribunal.
 *
 * Rate-limited like a post is, on its own budget: without that the report button
 * is a flood vector aimed at the Tribunal's intake queue instead of at a room,
 * which is worse — it costs volunteer reviewers' attention rather than screen
 * space.
 */
@Service
class ChatReportService(
    private val chatReportRepository: ChatReportRepository,
    private val chatRepository: ChatRepository,
    private val userService: UserService,
    private val rateLimiter: ChatRateLimiter,
    private val chatCasePort: ChatCasePort,
) {
    @Transactional
    fun report(
        authentication: Authentication,
        messageId: String,
        reason: String?,
    ) {
        val reporter = userService.getAuthenticatedUser(authentication)

        val id =
            runCatching { UUID.fromString(messageId) }.getOrNull()
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "Not a message id")

        val message =
            chatRepository.findById(id).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "No message with id $messageId")
            }

        // A SYSTEM message has no author, so there is nobody for a panel to
        // judge; reporting one can only waste a review.
        val accused =
            message.fromUser?.nickname
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "That message has no author")

        if (accused == reporter.nickname) {
            throw ApiException(HttpStatus.BAD_REQUEST, "You cannot report your own message")
        }

        // Silently satisfied rather than an error: the reporter's intent is
        // already recorded, and telling them "already reported" only invites
        // them to go looking for another way to say it.
        if (chatReportRepository.existsByMessageIdAndReporterNickname(id, reporter.nickname)) return

        if (!rateLimiter.checkReport(reporter.id!!)) {
            throw ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many reports; try again later")
        }

        val caseId =
            chatCasePort.openChatAbuseCase(
                accusedNickname = accused,
                reporterNickname = reporter.nickname,
                evidence = message.content.orEmpty(),
            )

        chatReportRepository.save(
            ChatReport(
                messageId = id,
                roomKey = message.lobbyGameId,
                reporterNickname = reporter.nickname,
                accusedNickname = accused,
                reason = reason,
                caseId = caseId,
            ),
        )
    }
}
