package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.util.Date

/**
 * One tournament inside a campaign, and what the brand's boost did there.
 *
 * [tournamentId] is a plain `String`, **not** a `@ManyToOne`. The database
 * foreign key is fine — `sponsor` may depend on `tournament` — but a lazy
 * association would invite this module to walk into tournament state from a
 * read path. It asks `tournament` for rows through its query service instead,
 * which keeps the seam visible.
 *
 * `UNIQUE(tournament_id)` is the double-count guard: one event belongs to at
 * most one campaign, so a settlement replayed cannot be booked twice.
 */
@Entity
@Table(
    name = "sponsor_campaign_events",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_sponsor_campaign_events_tournament", columnNames = ["tournament_id"]),
    ],
)
class SponsorCampaignEvent(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "campaign_id", nullable = false)
    val campaign: SponsorCampaign,

    @Column(name = "tournament_id", nullable = false, length = 16)
    val tournamentId: String,

    /** What was promised to this event's pool. */
    @Column(nullable = false, precision = 19, scale = 2)
    val boost: BigDecimal = BigDecimal.ZERO,

    @Column(name = "escrowed_at")
    val escrowedAt: Date? = null,

    @Column(name = "paid_amount", nullable = false, precision = 19, scale = 2)
    val paidAmount: BigDecimal = BigDecimal.ZERO,

    @Column(name = "refunded_amount", nullable = false, precision = 19, scale = 2)
    val refundedAmount: BigDecimal = BigDecimal.ZERO,
) : AbstractEntity()

fun SponsorCampaignEvent.copy(
    boost: BigDecimal = this.boost,
    escrowedAt: Date? = this.escrowedAt,
    paidAmount: BigDecimal = this.paidAmount,
    refundedAmount: BigDecimal = this.refundedAmount,
): SponsorCampaignEvent = SponsorCampaignEvent(
    id = this.id,
    campaign = this.campaign,
    tournamentId = this.tournamentId,
    boost = boost,
    escrowedAt = escrowedAt,
    paidAmount = paidAmount,
    refundedAmount = refundedAmount,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
