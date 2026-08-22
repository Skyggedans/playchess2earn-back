package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.util.Date

/**
 * What became of one brand's contribution to one event.
 *
 * The receipt, modelled on [FairPlayRefund][com.playchess2earn.chess.money.FairPlayRefund]
 * and for the same reason: the amounts are kept apart rather than netted
 * because they mean different things and a brand reconciles against all of
 * them. [boostPromised] is what was advertised, [boostPaid] is what reached a
 * winner, [boostRefunded] is what came back because a paying place went
 * unfilled or the event was cancelled. The first always equals the sum of the
 * other two.
 *
 * `UNIQUE(tournament_id)` is the double-count guard. Events re-publish, and a
 * receipt written twice would double every figure on the dashboard.
 *
 * [tournamentId] and [funderUserId] are plain scalars with no entity
 * association: this row must outlive both, and `sponsor` reads tournaments
 * through a query service rather than by lazy navigation.
 */
@Entity
@Table(
    name = "sponsor_settlements",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_sponsor_settlements_tournament", columnNames = ["tournament_id"]),
    ],
    indexes = [
        Index(name = "idx_sponsor_settlements_sponsor", columnList = "sponsor_id, paid_at"),
    ],
)
class SponsorSettlement(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "sponsor_id", nullable = false)
    val sponsorId: Long,

    @Column(name = "campaign_id")
    val campaignId: Long? = null,

    @Column(name = "tournament_id", nullable = false, length = 16)
    val tournamentId: String,

    @Column(name = "funder_user_id", nullable = false)
    val funderUserId: Long,

    @Column(name = "boost_promised", nullable = false, precision = 19, scale = 2)
    val boostPromised: BigDecimal = BigDecimal.ZERO,

    @Column(name = "boost_paid", nullable = false, precision = 19, scale = 2)
    val boostPaid: BigDecimal = BigDecimal.ZERO,

    @Column(name = "boost_refunded", nullable = false, precision = 19, scale = 2)
    val boostRefunded: BigDecimal = BigDecimal.ZERO,

    @Column(name = "fee_amount", nullable = false, precision = 19, scale = 2)
    val feeAmount: BigDecimal = BigDecimal.ZERO,

    @Column(name = "paid_at", nullable = false)
    val paidAt: Date,
) : AbstractEntity()
