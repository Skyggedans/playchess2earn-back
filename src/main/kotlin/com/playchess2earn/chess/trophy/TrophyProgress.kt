package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*
import java.util.*


/**
 * One user's progress towards one trophy, materialised lazily on first read.
 *
 * Only [have] is stored — the accumulator that is expensive to derive. The tier
 * reached, the XP earned and the rarity are rules, and rules live in
 * [TrophyCatalog]: deriving them keeps a retuned target from silently
 * disagreeing with rows written under the old one.
 *
 * [computedAt] is the freshness marker rather than [AbstractEntity.updatedAt],
 * which a no-change recompute would not bump — the row would then recompute on
 * every read forever. NULL means stale.
 */
@Entity
@Table(
    name = "trophy_progress",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["user_id", "trophy_key"]),
    ],
)
class TrophyProgress(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,

    @Column(name = "trophy_key", nullable = false)
    @Enumerated(EnumType.STRING)
    val key: TrophyKey,

    @Column
    val have: Long = 0,

    /** Nickname of the opponent faced most; only [TrophyKey.RIVALRY] sets it. */
    @Column
    val rival: String? = null,

    /**
     * A lock that depends on *this user* — today only [TrophyKey.JUROR]'s
     * [TrophyLock.MODERATOR_ONLY]. Measured state, like [rival]. The catalog's
     * static locks are rules and are not stored here.
     */
    @Column(name = "lock_reason")
    @Enumerated(EnumType.STRING)
    val lockReason: TrophyLock? = null,

    @Column(name = "computed_at")
    val computedAt: Date? = null,
) : AbstractEntity()

/**
 * JPA entities cannot be data classes, so the copy is hand-written. Every
 * mutable field must be listed here — one forgotten is silently dropped on
 * every update.
 */
fun TrophyProgress.copy(
    have: Long = this.have,
    rival: String? = this.rival,
    lockReason: TrophyLock? = this.lockReason,
    computedAt: Date? = this.computedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): TrophyProgress = TrophyProgress(
    id = this.id,
    user = this.user,
    key = this.key,
    have = have,
    rival = rival,
    lockReason = lockReason,
    computedAt = computedAt,
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}
