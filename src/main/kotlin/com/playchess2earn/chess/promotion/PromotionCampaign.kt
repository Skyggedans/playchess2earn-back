package com.playchess2earn.chess.promotion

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
import java.time.Instant
import java.util.Date

/**
 * A promotion campaign (EG-815): a period, who may take part, how many
 * attempts they get, the draw and what it pays.
 *
 * The rule blocks are stored as JSON ([PromotionRuleCodec]) so a new mechanic
 * brings its own block without a column per knob. Once [status] leaves
 * [PromotionStatus.DRAFT] they are frozen: the published odds are a promise.
 *
 * [budgetUsedUsd] is the cash already issued, written under the campaign's row
 * lock with every cash prize, so the budget can never be passed by two draws
 * at once.
 */
@Entity
@Table(
    name = "promotion_campaigns",
    indexes = [
        Index(name = "idx_promotion_campaigns_status", columnList = "status, starts_at"),
    ],
)
class PromotionCampaign(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(nullable = false, length = 120)
    val name: String,
    @Column(nullable = false, columnDefinition = "text")
    val description: String = "",
    @Column(name = "art_url", length = 1024)
    val artUrl: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    val status: PromotionStatus = PromotionStatus.DRAFT,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    val mechanic: PromotionMechanic = PromotionMechanic.PAWN_PROMOTION,
    /** UTC, inclusive. */
    @Column(name = "starts_at", nullable = false)
    val startsAt: Instant,
    /** UTC, exclusive. */
    @Column(name = "ends_at", nullable = false)
    val endsAt: Instant,
    @Column(name = "eligibility_json", nullable = false, columnDefinition = "text")
    val eligibilityJson: String,
    @Column(name = "attempts_json", nullable = false, columnDefinition = "text")
    val attemptsJson: String,
    @Column(name = "prizes_json", nullable = false, columnDefinition = "text")
    val prizesJson: String,
    /** The [mechanic]'s own block — a [PawnPromotionConfig] for Pawn Promotion. */
    @Column(name = "mechanic_json", nullable = false, columnDefinition = "text")
    val mechanicJson: String,
    @Column(name = "budget_usd", nullable = false, precision = 38, scale = 2)
    val budgetUsd: BigDecimal = BigDecimal.ZERO,
    @Column(name = "budget_used_usd", nullable = false, precision = 38, scale = 2)
    val budgetUsedUsd: BigDecimal = BigDecimal.ZERO,
    @Enumerated(EnumType.STRING)
    @Column(name = "payout_type", nullable = false, length = 16)
    val payoutType: PromotionPayoutType = PromotionPayoutType.BONUS,
    @Column(name = "wagering_multiplier", nullable = false)
    val wageringMultiplier: Int = 0,
    /** Days a cash prize's bonus stays on the bonus balance before an unconverted one is voided. */
    @Column(name = "bonus_expiry_days", nullable = false)
    val bonusExpiryDays: Int = DEFAULT_BONUS_EXPIRY_DAYS,
    /** ISO alpha-2 codes, comma-separated; empty = every country GeoGuard allows. */
    @Column(name = "allowed_countries", nullable = false, length = 1024)
    val allowedCountries: String = "",
    /** ISO alpha-2 codes, comma-separated; refused even where GeoGuard allows. */
    @Column(name = "blocked_countries", nullable = false, length = 1024)
    val blockedCountries: String = "",
    @Column(name = "created_by_user_id")
    val createdByUserId: Long? = null,
    @Column(name = "activated_at")
    val activatedAt: Instant? = null,
    @Column(name = "closed_at")
    val closedAt: Instant? = null,
) : AbstractEntity() {
    val eligibility: EligibilityRule get() = PromotionRuleCodec.eligibility(eligibilityJson)

    val attempts: AttemptsRule get() = PromotionRuleCodec.attempts(attemptsJson)

    val prizes: List<TierPrize> get() = PromotionRuleCodec.prizes(prizesJson)

    val pawnPromotion: PawnPromotionConfig get() = PromotionRuleCodec.pawnPromotion(mechanicJson)

    val allowedCountrySet: Set<String> get() = countries(allowedCountries)

    val blockedCountrySet: Set<String> get() = countries(blockedCountries)

    fun isLive(now: Instant): Boolean = status == PromotionStatus.ACTIVE && !now.isBefore(startsAt) && now.isBefore(endsAt)

    fun prizeFor(tier: PrizeTier): TierPrize? = prizes.firstOrNull { it.tier == tier }

    private fun countries(joined: String): Set<String> =
        joined
            .split(',')
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }
            .toSet()

    companion object {
        const val DEFAULT_BONUS_EXPIRY_DAYS = 30
    }
}

fun PromotionCampaign.copy(
    name: String = this.name,
    description: String = this.description,
    artUrl: String? = this.artUrl,
    status: PromotionStatus = this.status,
    mechanic: PromotionMechanic = this.mechanic,
    startsAt: Instant = this.startsAt,
    endsAt: Instant = this.endsAt,
    eligibilityJson: String = this.eligibilityJson,
    attemptsJson: String = this.attemptsJson,
    prizesJson: String = this.prizesJson,
    mechanicJson: String = this.mechanicJson,
    budgetUsd: BigDecimal = this.budgetUsd,
    budgetUsedUsd: BigDecimal = this.budgetUsedUsd,
    payoutType: PromotionPayoutType = this.payoutType,
    wageringMultiplier: Int = this.wageringMultiplier,
    bonusExpiryDays: Int = this.bonusExpiryDays,
    allowedCountries: String = this.allowedCountries,
    blockedCountries: String = this.blockedCountries,
    activatedAt: Instant? = this.activatedAt,
    closedAt: Instant? = this.closedAt,
    createdAt: Date? = this.createdAt,
): PromotionCampaign =
    PromotionCampaign(
        id = this.id,
        name = name,
        description = description,
        artUrl = artUrl,
        status = status,
        mechanic = mechanic,
        startsAt = startsAt,
        endsAt = endsAt,
        eligibilityJson = eligibilityJson,
        attemptsJson = attemptsJson,
        prizesJson = prizesJson,
        mechanicJson = mechanicJson,
        budgetUsd = budgetUsd,
        budgetUsedUsd = budgetUsedUsd,
        payoutType = payoutType,
        wageringMultiplier = wageringMultiplier,
        bonusExpiryDays = bonusExpiryDays,
        allowedCountries = allowedCountries,
        blockedCountries = blockedCountries,
        createdByUserId = this.createdByUserId,
        activatedAt = activatedAt,
        closedAt = closedAt,
    ).apply {
        this.createdAt = createdAt
    }
