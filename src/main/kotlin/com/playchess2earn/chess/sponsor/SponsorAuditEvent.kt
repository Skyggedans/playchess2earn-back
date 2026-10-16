package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table

/**
 * One thing a person did on behalf of a brand.
 *
 * This is what makes the design's invariant — "brand actions signed by a user"
 * — checkable rather than aspirational. A brand cannot act; only its members
 * can, and each mutation leaves a row naming which one.
 *
 * Both ids are scalars with no FK. The row must outlive both the brand and the
 * actor: an audit trail that a `CLOSED` brand or a deleted account can erase is
 * not an audit trail. Same reasoning `account_locks.case_id` gives.
 */
@Entity
@Table(
    name = "sponsor_audit_events",
    indexes = [
        Index(name = "idx_sponsor_audit_events_sponsor", columnList = "sponsor_id, id"),
    ],
)
class SponsorAuditEvent(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "sponsor_id", nullable = false)
    val sponsorId: Long,

    /** Null only for a platform action with no human behind it. */
    @Column(name = "actor_user_id")
    val actorUserId: Long? = null,

    @Column(nullable = false, length = 64)
    val action: String,

    @Column(length = 400)
    val detail: String? = null,
) : AbstractEntity() {
    companion object {
        const val REGISTERED = "REGISTERED"
        const val UPDATED = "UPDATED"
        const val SUBMITTED = "SUBMITTED"
        const val VERIFIED = "VERIFIED"
        const val REJECTED = "REJECTED"
        const val CLOSED = "CLOSED"
        const val LOGO_UPLOADED = "LOGO_UPLOADED"
        const val MEMBER_ADDED = "MEMBER_ADDED"
        const val MEMBER_ROLE_CHANGED = "MEMBER_ROLE_CHANGED"
        const val MEMBER_REMOVED = "MEMBER_REMOVED"
        const val BILLING_CHANGED = "BILLING_CHANGED"
        const val CAMPAIGN_CREATED = "CAMPAIGN_CREATED"
        const val CAMPAIGN_UPDATED = "CAMPAIGN_UPDATED"
        const val CAMPAIGN_LAUNCHED = "CAMPAIGN_LAUNCHED"
        const val CAMPAIGN_CANCELLED = "CAMPAIGN_CANCELLED"
        const val CAMPAIGN_COMPLETED = "CAMPAIGN_COMPLETED"
        const val CAMPAIGN_EVENT_ADDED = "CAMPAIGN_EVENT_ADDED"
        const val CAMPAIGN_EVENT_REMOVED = "CAMPAIGN_EVENT_REMOVED"
    }
}
