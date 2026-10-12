package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*


/**
 * One immutable entry in a user's reputation log: the signed [delta] applied,
 * the human-readable [reason] and who decided it ([source]). `createdAt` (from
 * [AbstractEntity]) is the event's timestamp; the log powers the profile
 * Reputation tab's history and its derived trend. [gameId] is a plain scalar
 * (no `Game` entity reference) so the `game` module stays free of `reputation`.
 */
@Entity
@Table(
    name = "reputation_events",
    indexes = [
        Index(name = "idx_reputation_events_user", columnList = "user_id, created_at"),
    ],
    // One event per tribunal case and source: a verdict's penalty once, an
    // overturn's correction once (EG-531). The resolution is serialised on
    // the case's row; this is the backstop. Events with no case never
    // collide: Postgres keeps NULLs distinct.
    uniqueConstraints = [
        UniqueConstraint(name = "uq_reputation_events_case_source", columnNames = ["case_id", "source"]),
    ],
)
class ReputationEvent(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,

    @Column
    val delta: Int,

    @Column
    val reason: String,

    @Column
    @Enumerated(EnumType.STRING)
    val source: ReputationSource,

    /** Future Tribunal case reference; null for automatic / system events. */
    @Column(name = "case_id")
    val caseId: Long? = null,

    /** The game that triggered this event, when applicable. */
    @Column(name = "game_id")
    val gameId: String? = null,
) : AbstractEntity()
