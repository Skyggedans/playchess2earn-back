package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDate

/**
 * What Kickstarter attributed to one tag (EG-875), typed in or imported from
 * the referral dashboard. A re-import replaces the row of the same tag.
 */
@Entity
@Table(
    name = "kickstarter_tag_results",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_tag_results_tag", columnNames = ["tag"])],
)
class KickstarterTagResult(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(nullable = false, length = 64)
    val tag: String,
    @Column(nullable = false)
    val pledges: Int,
    @Column(name = "amount_cents", nullable = false)
    val amountCents: Long,
    @Column(name = "dropped_pledges", nullable = false)
    val droppedPledges: Int = 0,
    @Column(name = "dropped_cents", nullable = false)
    val droppedCents: Long = 0,
    @Column(name = "min_tier_pledges", nullable = false)
    val minTierPledges: Int = 0,
    @Column(name = "min_tier_cents", nullable = false)
    val minTierCents: Long = 0,
) : AbstractEntity() {
    fun toResult(): TagResult =
        TagResult(
            tag = tag,
            pledges = pledges,
            amountCents = amountCents,
            droppedCents = droppedCents,
            minTierCents = minTierCents,
            droppedPledges = droppedPledges,
            minTierPledges = minTierPledges,
        )
}

interface KickstarterTagResultRepository : JpaRepository<KickstarterTagResult, Long> {
    fun findByTag(tag: String): KickstarterTagResult?
}

/** One creator's payout from the pool, settled by hand outside the platform. */
@Entity
@Table(
    name = "kickstarter_payouts",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_payouts_influencer", columnNames = ["influencer_id"])],
)
class KickstarterPayout(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "influencer_id", nullable = false)
    val influencerId: Long,
    @Column(name = "amount_cents", nullable = false)
    val amountCents: Long,
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val status: KickstarterPayoutStatus = KickstarterPayoutStatus.TO_PAY,
    @Column(name = "paid_on")
    val paidOn: LocalDate? = null,
    @Column(length = 60)
    val method: String? = null,
    @Column(length = 500)
    val comment: String? = null,
) : AbstractEntity()

fun KickstarterPayout.copy(
    amountCents: Long = this.amountCents,
    status: KickstarterPayoutStatus = this.status,
    paidOn: LocalDate? = this.paidOn,
    method: String? = this.method,
    comment: String? = this.comment,
): KickstarterPayout =
    KickstarterPayout(
        id = this.id,
        influencerId = this.influencerId,
        amountCents = amountCents,
        status = status,
        paidOn = paidOn,
        method = method,
        comment = comment,
    ).apply {
        createdAt = this@copy.createdAt
    }

enum class KickstarterPayoutStatus {
    TO_PAY,
    PAID,
}

interface KickstarterPayoutRepository : JpaRepository<KickstarterPayout, Long> {
    fun findByInfluencerId(influencerId: Long): KickstarterPayout?
}
