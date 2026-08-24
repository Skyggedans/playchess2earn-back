package com.playchess2earn.chess.chat

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.util.Date

/**
 * One 1:1 thread — the inbox side of a direct conversation.
 *
 * The messages themselves are ordinary [ChatMessage] rows of type
 * [ChatMessageType.PRIVATE], keyed on [roomKey] in the same free-text room
 * column every other room uses. That is what buys the whole existing machinery
 * for free: normalisation, mutes, flood control, reporting, hide-on-verdict,
 * retention and reply/quote all work on a DM without a line of new code.
 *
 * What a room does NOT have, and an inbox needs, is this row: a per-pair
 * aggregate with unread counts, a preview and a stable ordering.
 */
@Entity
@Table(
    name = "direct_conversations",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_direct_conversations_pair", columnNames = ["low_user_id", "high_user_id"]),
    ],
    indexes = [
        Index(name = "idx_direct_conversations_low", columnList = "low_user_id, last_message_at"),
        Index(name = "idx_direct_conversations_high", columnList = "high_user_id, last_message_at"),
    ],
)
class DirectConversation(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    /**
     * An ORDERED pair, not requester/addressee: a conversation is symmetric, and
     * the unique index over the ordered pair is the only level at which two
     * people opening the same thread at once cannot both succeed.
     */
    @Column(name = "low_user_id", nullable = false)
    val lowUserId: Long,
    @Column(name = "high_user_id", nullable = false)
    val highUserId: Long,
    /** The `chat_messages.lobby_game_id` these messages carry: `dm:{low}:{high}`. */
    @Column(name = "room_key", nullable = false)
    val roomKey: String,
    @Column(name = "last_message_at")
    val lastMessageAt: Date? = null,
    @Column(name = "last_message_preview", columnDefinition = "text")
    val lastMessagePreview: String? = null,
    /**
     * Per-side high-water marks rather than flipping `ChatMessage.read` per row.
     *
     * Marking a thread read is then ONE write instead of N, and the unread count
     * survives the retention sweep deleting the rows it counted.
     * [ChatMessage.read] stays what it has always been: unused.
     */
    @Column(name = "low_last_read_at")
    val lowLastReadAt: Date? = null,
    @Column(name = "high_last_read_at")
    val highLastReadAt: Date? = null,
) : AbstractEntity() {
    fun isParticipant(userId: Long): Boolean = userId == lowUserId || userId == highUserId

    fun otherThan(userId: Long): Long = if (userId == lowUserId) highUserId else lowUserId

    fun lastReadFor(userId: Long): Date? = if (userId == lowUserId) lowLastReadAt else highLastReadAt

    companion object {
        fun roomKeyFor(a: Long, b: Long): String = "dm:${minOf(a, b)}:${maxOf(a, b)}"
    }
}

/** Mutable columns only — the [DirectConversation.lowUserId] pair is write-once. */
fun DirectConversation.copy(
    lastMessageAt: Date? = this.lastMessageAt,
    lastMessagePreview: String? = this.lastMessagePreview,
    lowLastReadAt: Date? = this.lowLastReadAt,
    highLastReadAt: Date? = this.highLastReadAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): DirectConversation =
    DirectConversation(
        id = this.id,
        lowUserId = this.lowUserId,
        highUserId = this.highUserId,
        roomKey = this.roomKey,
        lastMessageAt = lastMessageAt,
        lastMessagePreview = lastMessagePreview,
        lowLastReadAt = lowLastReadAt,
        highLastReadAt = highLastReadAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
