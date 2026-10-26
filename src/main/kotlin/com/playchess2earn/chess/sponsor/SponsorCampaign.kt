package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.math.BigDecimal
import java.util.Date

/**
 * A run of sponsorship a brand buys: some events, a prize-boost budget, and the
 * service fee on it.
 *
 * The money columns are kept apart rather than reduced to one figure, for the
 * reason [FairPlayRefund][com.playchess2earn.chess.money.FairPlayRefund] gives:
 * a brand reconciles against what it promised, what was won and what came back,
 * and a single net number answers none of those questions.
 *
 * [fundedByUserId] is the billing member at the moment of funding, captured
 * here rather than read from [SponsorMember] at settlement. Billing can change
 * hands; the person whose balance was actually held must not.
 */
@Entity
@Table(
    name = "sponsor_campaigns",
    indexes = [
        Index(name = "idx_sponsor_campaigns_sponsor", columnList = "sponsor_id, id"),
    ],
)
class SponsorCampaign(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "sponsor_id", nullable = false)
    val sponsor: Sponsor,

    @Column(nullable = false, length = 120)
    val name: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val status: SponsorCampaignStatus = SponsorCampaignStatus.DRAFT,

    /** What the brand said it would spend on prize boosts across the events. */
    @Column(name = "prize_boost_budget", nullable = false, precision = 19, scale = 2)
    val prizeBoostBudget: BigDecimal = BigDecimal.ZERO,

    /** The service fee held alongside it, under `REF_SPONSORSHIP`. */
    @Column(name = "fee_amount", nullable = false, precision = 19, scale = 2)
    val feeAmount: BigDecimal = BigDecimal.ZERO,

    /** What the brand set aside for missions, on top of the prize boosts. */
    @Column(name = "mission_budget", nullable = false, precision = 19, scale = 2)
    val missionBudget: BigDecimal = BigDecimal.ZERO,

    /**
     * Sum of the budgets actually handed to missions. Never exceeds it.
     *
     * Written only by [SponsorCampaignRepository.commitToMissions] and
     * [SponsorCampaignRepository.releaseFromMissions]: a save of a copy of the
     * campaign leaves it alone (EG-532).
     */
    @Column(name = "committed_missions", nullable = false, updatable = false, precision = 19, scale = 2)
    val committedMissions: BigDecimal = BigDecimal.ZERO,

    /**
     * Sum of the boosts actually escrowed onto events. Never exceeds the budget.
     *
     * Written only by [SponsorCampaignRepository.commitBoost]: a save of a copy
     * of the campaign leaves it alone (EG-552).
     */
    @Column(name = "committed_boost", nullable = false, updatable = false, precision = 19, scale = 2)
    val committedBoost: BigDecimal = BigDecimal.ZERO,

    /** Sum of the boosts that reached a winner. */
    @Column(name = "spent_boost", nullable = false, precision = 19, scale = 2)
    val spentBoost: BigDecimal = BigDecimal.ZERO,

    /** Sum of the boosts that came back — unfilled places and cancelled events. */
    @Column(name = "refunded_boost", nullable = false, precision = 19, scale = 2)
    val refundedBoost: BigDecimal = BigDecimal.ZERO,

    @Column(name = "funded_by_user_id")
    val fundedByUserId: Long? = null,

    @Column(name = "funded_at")
    val fundedAt: Date? = null,

    @Column(name = "settled_at")
    val settledAt: Date? = null,

    /**
     * The package the brand opened the campaign on (`event`, `series`, …), or
     * null for one opened without a package. Fixed at create, which is why
     * [copy] carries it and takes no new value: an edit replaces every field it
     * sends, and a client that never sent this one would otherwise wipe it.
     */
    @Column(name = "package_id", length = 32)
    val packageId: String? = null,

    /**
     * When the campaign's term ends: set at launch, from the package's
     * `periodDays`, and null for a package without a term. After it the
     * campaign takes no more events and closes once the ones it has settle.
     */
    @Column(name = "ends_at")
    val endsAt: Date? = null,
) : AbstractEntity() {
    /**
     * Whether an event may join the campaign at [now]: it is live, and its
     * term, if it has one, has not ended. The attach path, the budget the
     * tournament create path reads and the client's flag all ask this one
     * question, so none of them can still offer a campaign the others refuse.
     */
    fun takesEvents(now: Date): Boolean =
        status == SponsorCampaignStatus.LIVE && endsAt.let { it == null || now.before(it) }

    /**
     * Whether an event starting at [start] begins inside the term — always
     * true for a campaign that has none.
     *
     * Asked of the event, not of the clock, and so a separate question from
     * [takesEvents]: a campaign waits for every event it holds before it
     * closes, so one attached on the last day that starts three months later
     * would hold the fee and the mission money until then, and the thirty days
     * the brand bought would not be thirty days (EG-627). Both ways into a
     * campaign ask this — the create path through the port, the brand's own
     * picker over each row it offers.
     */
    fun startsInsideTerm(start: Date): Boolean = endsAt.let { it == null || start.before(it) }
}

fun SponsorCampaign.copy(
    name: String = this.name,
    status: SponsorCampaignStatus = this.status,
    prizeBoostBudget: BigDecimal = this.prizeBoostBudget,
    feeAmount: BigDecimal = this.feeAmount,
    missionBudget: BigDecimal = this.missionBudget,
    committedMissions: BigDecimal = this.committedMissions,
    committedBoost: BigDecimal = this.committedBoost,
    spentBoost: BigDecimal = this.spentBoost,
    refundedBoost: BigDecimal = this.refundedBoost,
    fundedByUserId: Long? = this.fundedByUserId,
    fundedAt: Date? = this.fundedAt,
    settledAt: Date? = this.settledAt,
    endsAt: Date? = this.endsAt,
): SponsorCampaign = SponsorCampaign(
    id = this.id,
    sponsor = this.sponsor,
    name = name,
    status = status,
    prizeBoostBudget = prizeBoostBudget,
    feeAmount = feeAmount,
    missionBudget = missionBudget,
    committedMissions = committedMissions,
    committedBoost = committedBoost,
    spentBoost = spentBoost,
    refundedBoost = refundedBoost,
    fundedByUserId = fundedByUserId,
    fundedAt = fundedAt,
    settledAt = settledAt,
    packageId = this.packageId,
    endsAt = endsAt,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
