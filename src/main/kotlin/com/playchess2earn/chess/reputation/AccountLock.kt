package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.AccountLockKind
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.shared.reputation.ReputationBand
import jakarta.persistence.*
import java.util.Date


/**
 * An account access sanction. Created by a GUILTY Tribunal verdict on a
 * lock-worthy case type (`TribunalCaseType.lockPolicy`). The locked player can
 * still sign in — they must be able to read the verdict and appeal — but cannot
 * enter new games.
 *
 * Deliberately NOT derived from [ReputationBand]: reputation starts at 80 and
 * the harshest single penalty is −40, so no verdict can reach the SUSPENDED
 * floor of 30. A lock is decided, not inferred.
 *
 * [caseId] is a plain scalar (no `TribunalCase` reference) so `reputation` stays
 * free of `tribunal` — that edge already points the other way.
 */
@Entity
@Table(
    name = "account_locks",
    indexes = [
        Index(name = "idx_account_locks_user", columnList = "user_id"),
    ],
)
class AccountLock(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,

    @Column
    val reason: String,

    /** The Tribunal case this lock came from; null for a manual/system lock. */
    @Column(name = "case_id")
    val caseId: Long? = null,

    @Column(name = "locked_at")
    val lockedAt: Date,

    /** Null = permanent: liftable only by a successful appeal. */
    @Column(name = "locked_until")
    val lockedUntil: Date? = null,

    /** Null = never lifted. Lifted rows are kept as history. */
    @Column(name = "lifted_at")
    val liftedAt: Date? = null,

    @Column(name = "lift_reason")
    val liftReason: String? = null,

    /**
     * Whether the player keeps their wallet history and may withdraw (EG-782).
     * Every lock written before the kind existed is a FREEZE (V156); a BAN is
     * only ever an admin's explicit decision.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 16)
    val kind: AccountLockKind = AccountLockKind.FREEZE,
) : AbstractEntity() {
    /**
     * In force at [now]: never lifted, and not past its term (a null term is
     * permanent). Expiry is computed here rather than swept by a scheduler, so
     * there is no window in which a run-out term still blocks.
     */
    fun isInForce(now: Date): Boolean {
        val until = lockedUntil

        return liftedAt == null && (until == null || until.after(now))
    }
}

/**
 * A copy with the lift recorded.
 *
 * Spelled out rather than a Kotlin `copy()` because [AccountLock] is a JPA
 * entity, not a data class, and [id] has to be carried over or the save INSERTS
 * a second lock instead of lifting this one — leaving the player locked by the
 * new row while the archive says they won their appeal.
 */
fun AccountLock.copyLifted(liftedAt: Date, liftReason: String): AccountLock =
    AccountLock(
        id = id,
        user = user,
        reason = reason,
        caseId = caseId,
        lockedAt = lockedAt,
        lockedUntil = lockedUntil,
        liftedAt = liftedAt,
        liftReason = liftReason,
        kind = kind,
    ).apply {
        this.createdAt = this@copyLifted.createdAt
        this.updatedAt = this@copyLifted.updatedAt
    }
