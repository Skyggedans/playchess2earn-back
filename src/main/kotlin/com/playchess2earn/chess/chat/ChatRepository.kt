package com.playchess2earn.chess.chat

import org.springframework.data.jpa.repository.JpaRepository
import java.util.*

interface ChatRepository : JpaRepository<ChatMessage, UUID> {
    /**
     * The tail of a room, newest first.
     *
     * Hidden messages are excluded: a message the Tribunal convicted must stop
     * being served, and the history endpoint is the only place it could still
     * be read from.
     *
     * Bounded because the endpoint that serves it permits anonymous reads and
     * an arena room is platform-wide and runs for hours — unbounded it is a
     * free full-table scan for anybody with the URL. `Top200` has to be a
     * literal, so `chat.limits.history-size` is a ceiling that can be lowered
     * but not raised past this. Covered by
     * `idx_chat_messages_lobby_game_type_created`.
     */
    fun findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
        lobbyGameId: String,
        types: Collection<ChatMessageType>,
    ): List<ChatMessage>

}
