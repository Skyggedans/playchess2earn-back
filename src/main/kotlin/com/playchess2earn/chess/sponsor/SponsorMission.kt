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
 * One mission a brand bought, inside one campaign.
 *
 * ### Why the money is three columns and not one
 *
 * [paid] is what reached players. [committed] is what is promised to people who
 * have finished the mission but not yet claimed it. [totalBudget] is the
 * ceiling. Committing at the moment a claim becomes claimable — rather than at
 * payment — is what stops two hundred players hitting the bar on a budget of a
 * hundred payouts and a hundred of them being shown a Claim button that will
 * fail. The database holds `paid + refunded <= total_budget`; this class is not
 * trusted with it.
 *
 * ### Why the money and the status are never written from this class
 *
 * [status], [committed], [paid] and [refunded] are `updatable = false`, and
 * each move of them is a targeted, conditional update in
 * [SponsorMissionRepository]. Every write used to merge a whole copy of the
 * row: two players reaching the bar at once both read `committed` and both
 * wrote it plus one reward, so one promise was lost and one more player than
 * the budget covered was shown a Claim button; a copy read before the mission
 * ran out put it back to ACTIVE (EG-532). Now the database decides whether a
 * reward still fits, on the row as it stands, and a stale copy cannot carry
 * these columns back.
 *
 * ### Why [tournamentId] is a plain String
 *
 * Same reason [SponsorCampaignEvent] gives: the foreign key is fine — `sponsor`
 * may depend on `tournament` — but a lazy association would invite this module
 * to walk into tournament state from a read path. Null means the mission spans
 * the campaign rather than one event.
 *
 * ### The eligibility floor lives here, not in config
 *
 * Two brands running at once may want different floors, and a floor that moved
 * under a running mission would change who could earn from it halfway through.
 * The defaults come from [SponsorProperties]; the values that governed a given
 * mission stay on its row.
 */
@Entity
@Table(
    name = "sponsor_missions",
    indexes = [
        Index(name = "idx_sponsor_missions_campaign", columnList = "campaign_id, id"),
        Index(name = "idx_sponsor_missions_tournament", columnList = "tournament_id"),
    ],
)
class SponsorMission(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "campaign_id", nullable = false)
    val campaign: SponsorCampaign,

    /** Null when the mission spans the campaign rather than one event. */
    @Column(name = "tournament_id", length = 16)
    val tournamentId: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val template: MissionTemplate,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    val status: SponsorMissionStatus = SponsorMissionStatus.DRAFT,

    @Enumerated(EnumType.STRING)
    @Column(name = "reward_type", nullable = false)
    val rewardType: MissionRewardType = MissionRewardType.CASH,

    @Column(name = "reward_amount", nullable = false, precision = 19, scale = 2)
    val rewardAmount: BigDecimal = BigDecimal.ZERO,

    /** The `>= N` in the template's trigger. */
    @Column(nullable = false)
    val threshold: Int = 1,

    @Column(name = "cap_per_player", nullable = false)
    val capPerPlayer: Int = 1,

    /** Null means no per-day ceiling; the per-player one still applies. */
    @Column(name = "cap_per_day")
    val capPerDay: Int? = null,

    @Column(name = "total_budget", nullable = false, precision = 19, scale = 2)
    val totalBudget: BigDecimal = BigDecimal.ZERO,

    /** Reached a player. */
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    val paid: BigDecimal = BigDecimal.ZERO,

    /** Promised to a claim that has not been collected yet. */
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    val committed: BigDecimal = BigDecimal.ZERO,

    /** Went back unspent. */
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    val refunded: BigDecimal = BigDecimal.ZERO,

    @Column(name = "min_reputation", nullable = false)
    val minReputation: Int = 0,

    @Column(name = "min_account_age_days", nullable = false)
    val minAccountAgeDays: Int = 0,

    @Column(name = "requires_joined_event", nullable = false)
    val requiresJoinedEvent: Boolean = false,

    @Column(name = "expires_at")
    val expiresAt: Date? = null,
) : AbstractEntity() {
    /** What is left to promise anybody. Never negative. */
    val available: BigDecimal
        get() = missionFundLeft(totalBudget, paid, committed)

    /** Whether one more reward of this size still fits. */
    fun canPromise(amount: BigDecimal): Boolean = available >= amount
}

/**
 * What a mission's fund has left to promise anybody. Never negative.
 *
 * One function for both surfaces that answer it (EG-629): [SponsorMission] for
 * the REST read, and the push frame, which reads the same three numbers off
 * the row as scalars because a conditional update leaves the entity a
 * transaction loaded as it was read. Two copies of a subtraction with a clamp
 * on it are two things to drift, and a client told "-2 left" would be a worse
 * answer than zero — reachable, because a brand may reduce a budget under
 * commitments already made.
 */
fun missionFundLeft(
    totalBudget: BigDecimal,
    paid: BigDecimal,
    committed: BigDecimal,
): BigDecimal = totalBudget.subtract(paid).subtract(committed).max(BigDecimal.ZERO)

fun SponsorMission.copy(
    status: SponsorMissionStatus = this.status,
    rewardAmount: BigDecimal = this.rewardAmount,
    threshold: Int = this.threshold,
    capPerPlayer: Int = this.capPerPlayer,
    capPerDay: Int? = this.capPerDay,
    totalBudget: BigDecimal = this.totalBudget,
    paid: BigDecimal = this.paid,
    committed: BigDecimal = this.committed,
    refunded: BigDecimal = this.refunded,
    expiresAt: Date? = this.expiresAt,
): SponsorMission = SponsorMission(
    id = this.id,
    campaign = this.campaign,
    tournamentId = this.tournamentId,
    template = this.template,
    status = status,
    rewardType = this.rewardType,
    rewardAmount = rewardAmount,
    threshold = threshold,
    capPerPlayer = capPerPlayer,
    capPerDay = capPerDay,
    totalBudget = totalBudget,
    paid = paid,
    committed = committed,
    refunded = refunded,
    minReputation = this.minReputation,
    minAccountAgeDays = this.minAccountAgeDays,
    requiresJoinedEvent = this.requiresJoinedEvent,
    expiresAt = expiresAt,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
