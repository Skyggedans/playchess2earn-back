package com.playchess2earn.chess.chat

import org.springframework.data.jpa.repository.JpaRepository
import java.util.*


interface ChatRepository : JpaRepository<ChatMessage, UUID> {
    fun findAllByLobbyGameIdAndTypeInOrderByCreatedAtAsc(
        lobbyGameId: String,
        types: Collection<ChatMessageType>
    ): List<ChatMessage>
}
