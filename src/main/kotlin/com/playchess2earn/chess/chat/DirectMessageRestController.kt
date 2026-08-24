package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.ConversationDto
import com.playchess2earn.chess.chat.dto.ConversationSummaryDto
import com.playchess2earn.chess.chat.dto.OpenConversationRequest
import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import com.playchess2earn.chess.chat.dto.UnreadMessagesDto
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.Date

/**
 * The inbox side of direct messages. Sending rides STOMP, like every other room.
 *
 * Every path here falls through to the `anyRequest` authenticated default —
 * reading a public room is anonymous, but somebody's inbox never is — so this
 * needs no `WebSecurityConfig` rule at all.
 */
@RestController
@RequestMapping("/messages")
class DirectMessageRestController(
    private val directMessageService: DirectMessageService,
) {
    @GetMapping("/conversations")
    fun inbox(authentication: Authentication): List<ConversationSummaryDto> =
        directMessageService.inbox(authentication)

    /** Find or open the thread with one player — what the profile button calls. */
    @PostMapping("/conversations")
    fun open(
        authentication: Authentication,
        @Valid @RequestBody request: OpenConversationRequest,
    ): ConversationDto = directMessageService.openConversation(authentication, request.userId)

    /** One page, oldest-first. [before] is epoch millis and exclusive. */
    @GetMapping("/conversations/{conversationId}/messages")
    fun messages(
        authentication: Authentication,
        @PathVariable conversationId: Long,
        @RequestParam(required = false) before: Long?,
    ): List<StompChatMessageDto> =
        directMessageService.history(authentication, conversationId, before?.let(::Date))

    @PostMapping("/conversations/{conversationId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun markRead(
        authentication: Authentication,
        @PathVariable conversationId: Long,
    ) {
        directMessageService.markRead(authentication, conversationId)
    }

    @GetMapping("/unread-count")
    fun unreadCount(authentication: Authentication): UnreadMessagesDto =
        UnreadMessagesDto(directMessageService.unreadCount(authentication))
}
