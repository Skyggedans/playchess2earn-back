package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import java.math.BigDecimal
import java.util.Date

/**
 * A pause the player put on themselves: a timeout or a self-exclusion.
 *
 * One table for both, because they are the same shape with different
 * consequences, they are read by one query, they are mutually exclusive on
 * screen, and the de-escalation link in the exclusion dialog literally offers
 * to turn one into the other. [AccountLock][com.playchess2earn.chess.reputation.AccountLock]
 * already proves a single entity carries "permanent = null term".
 *
 * Deliberately NOT written as an `AccountLock`. A lock is a sanction the
 * Tribunal imposes; this is a choice the player makes. A lock bars all
 * gameplay, this bars only the money side. A lock replaces the app with the
 * lockout screen, this has to leave settings and casual play reachable. And a
 * break recorded as a lock would show up in the Tribunal audit trail and in
 * `/user/@me`'s `lock` field, which the client renders as a verdict.
 */
@Entity
@Table(
    name = "responsible_breaks",
    indexes = [
        Index(name = "idx_responsible_breaks_user", columnList = "user_id, started_at"),
    ],
)
class ResponsibleBreak(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false)
    val kind: ResponsibleBreakKind,

    @Column(name = "started_at", nullable = false)
    val startedAt: Date,

    /** Null = permanent. Only a self-exclusion may be permanent. */
    @Column(name = "ends_at")
    val endsAt: Date? = null,

    @Column(name = "reopen_requested_at")
    val reopenRequestedAt: Date? = null,

    /** [reopenRequestedAt] + 24h, never earlier than [endsAt]. */
    @Column(name = "reopen_effective_at")
    val reopenEffectiveAt: Date? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "payout_state")
    val payoutState: ResponsibleBreakPayoutState? = null,

    @Column(name = "payout_withdrawal_id")
    val payoutWithdrawalId: Long? = null,

    @Column(name = "payout_amount_usd", precision = 18, scale = 2)
    val payoutAmountUsd: BigDecimal? = null,

    /** Set once the "money play is open again" notice has gone out. */
    @Column(name = "ended_notified_at")
    val endedNotifiedAt: Date? = null,
) : AbstractEntity() {
    /**
     * In force at [now].
     *
     * A timeout runs out on its own. **A self-exclusion does not**: past its end
     * date it stays in force until reopening is asked for and the further 24
     * hours have passed — "the account reopens only when you ask". A permanent
     * exclusion has no end and no reopening, so it is always in force.
     *
     * Expiry is computed here rather than swept by a scheduler, so there is no
     * window in which a run-out term still blocks.
     */
    fun isInForce(now: Date): Boolean = when (kind) {
        ResponsibleBreakKind.TIMEOUT -> endsAt?.after(now) ?: true
        ResponsibleBreakKind.SELF_EXCLUSION -> reopenEffectiveAt?.after(now) ?: true
    }

    /**
     * When reopening may first be asked for: 30 days before the end. Null for a
     * permanent exclusion and for a timeout, neither of which is reopened —
     * a timeout simply runs out.
     */
    fun reopenableFrom(): Date? = endsAt
        ?.takeIf { kind == ResponsibleBreakKind.SELF_EXCLUSION }
        ?.let { Date(it.time - REOPEN_WINDOW_MS) }

    private companion object {
        const val REOPEN_WINDOW_MS = 30L * 24 * 60 * 60 * 1000
    }
}

fun ResponsibleBreak.copy(
    reopenRequestedAt: Date? = this.reopenRequestedAt,
    reopenEffectiveAt: Date? = this.reopenEffectiveAt,
    payoutState: ResponsibleBreakPayoutState? = this.payoutState,
    payoutWithdrawalId: Long? = this.payoutWithdrawalId,
    payoutAmountUsd: BigDecimal? = this.payoutAmountUsd,
    endedNotifiedAt: Date? = this.endedNotifiedAt,
): ResponsibleBreak = ResponsibleBreak(
    id = this.id,
    userId = this.userId,
    kind = this.kind,
    startedAt = this.startedAt,
    endsAt = this.endsAt,
    reopenRequestedAt = reopenRequestedAt,
    reopenEffectiveAt = reopenEffectiveAt,
    payoutState = payoutState,
    payoutWithdrawalId = payoutWithdrawalId,
    payoutAmountUsd = payoutAmountUsd,
    endedNotifiedAt = endedNotifiedAt,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
