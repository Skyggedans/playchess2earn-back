package com.playchess2earn.chess.chat

import org.springframework.data.jpa.repository.JpaRepository
import java.util.*


interface ChatRepository : JpaRepository<ChatMessage, UUID> {
    fun findAllByGameIdAndTypeOrderByCreatedAtAsc(
        gameId: String,
        type: ChatMessageType
    ): List<ChatMessage>
}
