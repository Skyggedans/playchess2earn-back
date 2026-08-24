package com.playchess2earn.chess.chat.dto

import com.playchess2earn.chess.user.dto.StompUserDto
import jakarta.validation.constraints.Positive

/** A thread, as the profile's Message button opens it. */
data class ConversationDto(
    val id: Long,
    val otherUser: StompUserDto?,
    val roomKey: String,
)

/** One row of the inbox. [lastMessageAt] is epoch millis. */
data class ConversationSummaryDto(
    val id: Long,
    val otherUser: StompUserDto?,
    val lastMessageAt: Long?,
    val lastMessagePreview: String?,
    val unreadCount: Long,
)

/** Body for opening (or finding) the thread with one player. */
data class OpenConversationRequest(
    @field:Positive(message = "userId must be a real user id")
    val userId: Long,
)

/** The header badge. */
data class UnreadMessagesDto(
    val count: Long,
)
