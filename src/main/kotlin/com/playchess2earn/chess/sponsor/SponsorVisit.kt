package com.playchess2earn.chess.sponsor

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
import jakarta.persistence.UniqueConstraint
import java.time.LocalDate

/** What was counted. Never a redemption — see [SponsorVisitKind.PERK_COPY]. */
enum class SponsorVisitKind {
    /** Somebody opened the brand's public page. */
    PAGE,

    /**
     * Somebody copied the brand's promo code.
     *
     * A copy, not a redemption. Redeeming happens at the merchant and the
     * platform cannot observe it; reporting copies as redemptions would sell a
     * brand a number nobody measured.
     */
    PERK_COPY,
}

/**
 * One deduplicated open of a brand's page, or one copy of its code.
 *
 * [visitorKey] is a salted SHA-256 of IP + User-Agent, exactly as
 * [ReferralVisit][com.playchess2earn.chess.referral.ReferralVisit] does it, so
 * no raw PII is stored and a repeat from the same device collapses onto the
 * unique constraint.
 *
 * **Deduplicated per day, not for ever.** `ReferralVisit` dedups for ever
 * because it is one stage of a funnel that happens once. This feeds a per-day
 * chart, and a lifetime key would flatten every bar after the first into zero.
 *
 * Nothing gates money on this. It is a display metric and, like its twin, it is
 * inflatable by anybody willing to script it — the accepted trade for a counter
 * that decides nothing.
 */
@Entity
@Table(
    name = "sponsor_visits",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_sponsor_visits",
            columnNames = ["sponsor_id", "kind", "visitor_key", "day"],
        ),
    ],
    indexes = [
        Index(name = "idx_sponsor_visits_sponsor", columnList = "sponsor_id, kind, day"),
    ],
)
class SponsorVisit(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "sponsor_id", nullable = false)
    val sponsorId: Long,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val kind: SponsorVisitKind,

    @Column(name = "visitor_key", nullable = false)
    val visitorKey: String,

    @Column(nullable = false)
    val day: LocalDate,
) : AbstractEntity()
