package com.playchess2earn.chess.referral

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*


/**
 * One dedup'd open of a `/join/{code}` link, feeding the funnel's "invited"
 * stage. [visitorKey] is a salted SHA-256 of IP + User-Agent, so no raw PII is
 * stored and a repeat open from the same device collapses onto the unique
 * constraint.
 *
 * [code] is a scalar with no FK to [ReferralCode]: a visit is recorded before
 * the code is validated, and an unknown code should cost a rejected insert, not
 * a join. Nothing here gates a reward — this is a display metric, and it is
 * trivially inflatable by anyone willing to script it. That is an accepted
 * trade: the only thing they inflate is their own vanity number.
 */
@Entity
@Table(
    name = "referral_visits",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_referral_visits", columnNames = ["code", "visitor_key"]),
    ],
    indexes = [
        Index(name = "idx_referral_visits_code", columnList = "code"),
    ],
)
class ReferralVisit(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(nullable = false)
    val code: String,

    @Column(name = "visitor_key", nullable = false)
    val visitorKey: String,
) : AbstractEntity()
