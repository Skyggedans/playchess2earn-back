package com.playchess2earn.chess.chat

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import java.util.UUID

/**
 * One person reporting one message.
 *
 * Deliberately not a [com.playchess2earn.chess.complaint.Complaint]: that entity
 * is keyed on a game and its service requires **both** parties to be players in
 * it. In a chat room the reporter is usually a spectator and may share no game
 * with the accused at all, so the invariant `complaint` enforces is simply false
 * here — and the evidence is one `chat_messages` row rather than a whole board.
 *
 * Nicknames rather than user references, matching `TribunalCase`, so the row
 * survives the account it accuses.
 */
@Entity
@Table(
    name = "chat_reports",
    indexes = [
        Index(name = "idx_chat_reports_message", columnList = "message_id"),
    ],
)
class ChatReport(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "message_id", nullable = false)
    val messageId: UUID,
    /** The room the message was posted in — a game id or a tournament id. */
    @Column(name = "room_key", nullable = false)
    val roomKey: String,
    @Column(name = "reporter_nickname", nullable = false)
    val reporterNickname: String,
    @Column(name = "accused_nickname", nullable = false)
    val accusedNickname: String,
    /** As long as ChatReportCreateDto accepts (EG-500). */
    @Column(name = "reason", length = 500)
    val reason: String? = null,
    /** The Tribunal case this report opened, or null when one already stood. */
    @Column(name = "case_id")
    val caseId: Long? = null,
) : AbstractEntity()
