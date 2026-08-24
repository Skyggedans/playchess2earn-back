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

    /**
     * One page of a direct thread, newest first and older than [before].
     *
     * A cursor rather than an offset, for the reason every merged feed here uses
     * one: new messages land at the head while a reader is paging back.
     * `Top50` is a literal that `chat.limits.direct-page-size` can lower but
     * never raise — the same constraint `Top200` above records.
     */
    fun findTop50ByLobbyGameIdAndHiddenFalseAndCreatedAtBeforeOrderByCreatedAtDesc(
        lobbyGameId: String,
        before: Date,
    ): List<ChatMessage>

    /**
     * The newest page of a direct thread — the cursor-less first read.
     *
     * A separate method rather than passing a far-future sentinel to the one
     * above: `Date(Long.MAX_VALUE)` is year 292278994, which Postgres rejects
     * with "timestamp out of range", so the first page of every thread would
     * have 500'd.
     */
    fun findTop50ByLobbyGameIdAndHiddenFalseOrderByCreatedAtDesc(
        lobbyGameId: String,
    ): List<ChatMessage>

    /**
     * Unread messages from the other side of a thread, against a per-side
     * high-water mark.
     */
    fun countByLobbyGameIdAndHiddenFalseAndFromUserIdAndCreatedAtAfter(
        lobbyGameId: String,
        fromUserId: Long,
        after: Date,
    ): Long

    /** The same count for a side that has never read the thread at all. */
    fun countByLobbyGameIdAndHiddenFalseAndFromUserId(
        lobbyGameId: String,
        fromUserId: Long,
    ): Long

    /**
     * One batch of messages past the retention window.
     *
     * Batched rather than a single bulk delete: the first sweep on a long-lived
     * database can face an enormous backlog, and one statement holding locks
     * over all of it is worse than several passes.
     */
    fun findTop500ByCreatedAtBefore(cutoff: Date): List<ChatMessage>

    /**
     * Every message a given Tribunal case hid.
     *
     * Exists so a successful appeal has something to reverse — which is the
     * reason [ChatMessage.hiddenByCaseId] was recorded in the first place, and
     * why hiding was never deletion. Keyed by case, so an overturn restores only
     * what THIS case took down and never a line some other case hid.
     */
    fun findAllByHiddenByCaseId(caseId: Long): List<ChatMessage>
}
