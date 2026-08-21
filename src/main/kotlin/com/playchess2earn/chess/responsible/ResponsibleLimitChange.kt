package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.persistence.AbstractEntity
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
 * One change to one limit: the pending-raise queue and the audit trail in the
 * same append-only table.
 *
 * A row per field rather than a JSON blob, for four reasons: the screen cancels
 * fields independently; a PARTIAL unique index is the only way to make "one
 * pending raise per field" true at the database level, and a blob cannot
 * express it; [effectiveAt] becomes a plain indexed column the notification
 * schedule reads; and a regulator asking "when did this player raise their
 * deposit cap" gets a row, not a diff of documents.
 *
 * A LOWERING writes a row too, with `effectiveAt == requestedAt` and
 * [appliedAt] already set, so the log is complete and "pending" is exactly
 * `appliedAt == null && cancelledAt == null`.
 */
@Entity
@Table(
    name = "responsible_limit_changes",
    indexes = [
        Index(name = "idx_responsible_limit_changes_user", columnList = "user_id, field"),
    ],
)
class ResponsibleLimitChange(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "field", nullable = false)
    val field: ResponsibleLimitField,

    /** Null = the cap was "No limit" before this change. */
    @Column(name = "from_usd", precision = 18, scale = 2)
    val fromUsd: BigDecimal? = null,

    /** Null = the cap becomes "No limit". */
    @Column(name = "to_usd", precision = 18, scale = 2)
    val toUsd: BigDecimal? = null,

    @Column(name = "requested_at", nullable = false)
    val requestedAt: Date,

    /** `requestedAt` for a lowering; `requestedAt + 24h` for a raise. */
    @Column(name = "effective_at", nullable = false)
    val effectiveAt: Date,

    /** When the new value reached [ResponsibleLimits]. Null while pending. */
    @Column(name = "applied_at")
    val appliedAt: Date? = null,

    @Column(name = "cancelled_at")
    val cancelledAt: Date? = null,
) : AbstractEntity() {
    /** Asked for, not yet landed on the row, not called off. */
    val isPending: Boolean
        get() = appliedAt == null && cancelledAt == null

    /**
     * The 24 hours have run out, so this IS the limit in force — whether or not
     * anything has got round to writing it onto the row yet. Computed rather
     * than swept, so there is no window in which the old cap still refuses.
     */
    fun isDue(now: Date): Boolean = isPending && !effectiveAt.after(now)
}

fun ResponsibleLimitChange.copy(
    appliedAt: Date? = this.appliedAt,
    cancelledAt: Date? = this.cancelledAt,
): ResponsibleLimitChange = ResponsibleLimitChange(
    id = this.id,
    userId = this.userId,
    field = this.field,
    fromUsd = this.fromUsd,
    toUsd = this.toUsd,
    requestedAt = this.requestedAt,
    effectiveAt = this.effectiveAt,
    appliedAt = appliedAt,
    cancelledAt = cancelledAt,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
