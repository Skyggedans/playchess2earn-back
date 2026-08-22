package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*
import java.util.Date

/**
 * A chat sanction. Created by a GUILTY Tribunal verdict on `CHAT_ABUSE`, whose
 * published penalty has always read "−5 reputation · 7-day chat mute" — a
 * sentence the code could not carry out until this existed.
 *
 * Deliberately not an [AccountLock] with a flag. A lock stops somebody entering
 * games; a mute stops them talking. Conflating them would mean either muting
 * every locked cheat or barring every rude player from playing, and neither is
 * the sentence that was published.
 *
 * [caseId] is a plain scalar (no `TribunalCase` reference) so `reputation` stays
 * free of `tribunal` — that edge already points the other way.
 */
@Entity
@Table(
    name = "chat_mutes",
    indexes = [
        Index(name = "idx_chat_mutes_user", columnList = "user_id"),
    ],
)
class ChatMute(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column
    val reason: String,
    /** The Tribunal case this mute came from; null for a manual/system mute. */
    @Column(name = "case_id")
    val caseId: Long? = null,
    @Column(name = "muted_at")
    val mutedAt: Date,
    /** Null = permanent: liftable only by a successful appeal. */
    @Column(name = "muted_until")
    val mutedUntil: Date? = null,
    /** Null = never lifted. Lifted rows are kept as history. */
    @Column(name = "lifted_at")
    val liftedAt: Date? = null,
    @Column(name = "lift_reason")
    val liftReason: String? = null,
) : AbstractEntity() {
    /**
     * In force at [now]: never lifted, and not past its term (a null term is
     * permanent). Expiry is computed here rather than swept by a scheduler, so
     * there is no window in which a run-out term still silences somebody.
     */
    fun isInForce(now: Date): Boolean {
        val until = mutedUntil

        return liftedAt == null && (until == null || until.after(now))
    }
}

/**
 * A copy with the lift recorded. Spelled out rather than a Kotlin `copy()` for
 * the same reason as `AccountLock.copyLifted`: [ChatMute] is a JPA entity and a
 * dropped [id] would insert a second mute instead of lifting this one.
 */
fun ChatMute.copyLifted(liftedAt: Date, liftReason: String): ChatMute =
    ChatMute(
        id = id,
        user = user,
        reason = reason,
        caseId = caseId,
        mutedAt = mutedAt,
        mutedUntil = mutedUntil,
        liftedAt = liftedAt,
        liftReason = liftReason,
    ).apply {
        this.createdAt = this@copyLifted.createdAt
        this.updatedAt = this@copyLifted.updatedAt
    }
