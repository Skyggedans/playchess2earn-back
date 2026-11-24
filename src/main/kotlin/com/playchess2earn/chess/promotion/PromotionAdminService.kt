package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.promotion.dto.AdminPromotionCampaignDto
import com.playchess2earn.chess.promotion.dto.PromotionCampaignRequest
import com.playchess2earn.chess.promotion.dto.PromotionStatsDto
import com.playchess2earn.chess.promotion.dto.PromotionTierStatsDto
import com.playchess2earn.chess.shared.exception.ApiException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant

/**
 * Campaigns as an admin writes them (EG-815): create and edit a draft, publish
 * it, close it, and read what it has paid.
 *
 * Every write validates the whole campaign, so a draft that saves is a draft
 * that can be published. Once published its rules are frozen — the odds on
 * the page are a promise to the players already drawing — and the only change
 * left is closing it. Writes take the campaign's row lock, the same one every
 * cash prize is issued under.
 */
@Service
class PromotionAdminService(
    private val campaignRepository: PromotionCampaignRepository,
    private val participantRepository: PromotionParticipantRepository,
    private val attemptRepository: PromotionAttemptRepository,
    private val prizeRepository: PromotionPrizeRepository,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun list(): List<AdminPromotionCampaignDto> = campaignRepository.findAllByOrderByCreatedAtDescIdDesc().map { it.toAdminDto() }

    @Transactional(readOnly = true)
    fun get(campaignId: Long): AdminPromotionCampaignDto = find(campaignId).toAdminDto()

    @Transactional
    fun create(
        request: PromotionCampaignRequest,
        adminId: Long,
    ): AdminPromotionCampaignDto {
        validate(request)

        val saved =
            campaignRepository.save(
                PromotionCampaign(
                    name = request.name.trim(),
                    description = request.description,
                    artUrl = request.artUrl?.takeIf { it.isNotBlank() },
                    mechanic = request.mechanic,
                    startsAt = Instant.ofEpochMilli(request.startsAt),
                    endsAt = Instant.ofEpochMilli(request.endsAt),
                    eligibilityJson = PromotionRuleCodec.write(request.eligibility),
                    attemptsJson = PromotionRuleCodec.write(request.attempts),
                    prizesJson = PromotionRuleCodec.write(request.prizes),
                    mechanicJson = PromotionRuleCodec.write(checkNotNull(request.pawnPromotion)),
                    budgetUsd = request.budgetUsd,
                    payoutType = request.payoutType,
                    wageringMultiplier = request.wageringMultiplier,
                    bonusExpiryDays = request.bonusExpiryDays,
                    allowedCountries = joined(request.allowedCountries),
                    blockedCountries = joined(request.blockedCountries),
                    createdByUserId = adminId,
                ),
            )

        log.info("Promotion {} created by admin {}", saved.id, adminId)

        return saved.toAdminDto()
    }

    @Transactional
    fun update(
        campaignId: Long,
        request: PromotionCampaignRequest,
    ): AdminPromotionCampaignDto {
        validate(request)

        val campaign = locked(campaignId)

        if (campaign.status != PromotionStatus.DRAFT) {
            throw ApiException(HttpStatus.CONFLICT, "A published promotion cannot be edited, only closed")
        }

        return campaignRepository
            .saveAndFlush(
                campaign.copy(
                    name = request.name.trim(),
                    description = request.description,
                    artUrl = request.artUrl?.takeIf { it.isNotBlank() },
                    mechanic = request.mechanic,
                    startsAt = Instant.ofEpochMilli(request.startsAt),
                    endsAt = Instant.ofEpochMilli(request.endsAt),
                    eligibilityJson = PromotionRuleCodec.write(request.eligibility),
                    attemptsJson = PromotionRuleCodec.write(request.attempts),
                    prizesJson = PromotionRuleCodec.write(request.prizes),
                    mechanicJson = PromotionRuleCodec.write(checkNotNull(request.pawnPromotion)),
                    budgetUsd = request.budgetUsd,
                    payoutType = request.payoutType,
                    wageringMultiplier = request.wageringMultiplier,
                    bonusExpiryDays = request.bonusExpiryDays,
                    allowedCountries = joined(request.allowedCountries),
                    blockedCountries = joined(request.blockedCountries),
                ),
            ).toAdminDto()
    }

    /** Publishes a draft. It is live from its start until its end. */
    @Transactional
    fun activate(campaignId: Long): AdminPromotionCampaignDto {
        val campaign = locked(campaignId)

        if (campaign.status != PromotionStatus.DRAFT) throw ApiException(HttpStatus.CONFLICT, "Only a draft can be published")

        if (!campaign.endsAt.isAfter(clock.instant())) throw ApiException(HttpStatus.BAD_REQUEST, "This promotion has already ended")

        log.info("Promotion {} published", campaignId)

        return campaignRepository
            .saveAndFlush(campaign.copy(status = PromotionStatus.ACTIVE, activatedAt = clock.instant()))
            .toAdminDto()
    }

    /** Ends a campaign for good: no start and no step from here on. */
    @Transactional
    fun close(campaignId: Long): AdminPromotionCampaignDto {
        val campaign = locked(campaignId)

        if (campaign.status == PromotionStatus.CLOSED) return campaign.toAdminDto()

        log.info("Promotion {} closed", campaignId)

        return campaignRepository
            .saveAndFlush(campaign.copy(status = PromotionStatus.CLOSED, closedAt = clock.instant()))
            .toAdminDto()
    }

    @Transactional(readOnly = true)
    fun stats(campaignId: Long): PromotionStatsDto {
        val campaign = find(campaignId)
        val issued = prizeRepository.issuedByTier(campaignId)
        val prizes = campaign.prizes

        return PromotionStatsDto(
            campaignId = campaignId,
            status = campaign.status.name,
            budgetUsd = campaign.budgetUsd,
            budgetUsedUsd = campaign.budgetUsedUsd,
            budgetLeftUsd = campaign.budgetUsd.subtract(campaign.budgetUsedUsd).max(BigDecimal.ZERO),
            participants = participantRepository.countByCampaignId(campaignId),
            attemptsStarted = attemptRepository.countByCampaignId(campaignId),
            attemptsInProgress = attemptRepository.countByCampaignIdAndStatus(campaignId, PromotionAttemptStatus.IN_PROGRESS),
            attemptsCaptured = attemptRepository.countByCampaignIdAndStatus(campaignId, PromotionAttemptStatus.CAPTURED),
            attemptsPromoted = attemptRepository.countByCampaignIdAndStatus(campaignId, PromotionAttemptStatus.PROMOTED),
            tiers =
                PrizeTier.entries.map { tier ->
                    val rows = issued.filter { it.getTier() == tier.name }
                    val line = prizes.firstOrNull { it.tier == tier }

                    PromotionTierStatsDto(
                        tier = tier.name,
                        configuredKind = line?.kind?.name,
                        issueCap = line?.issueCap,
                        issuedCash = rows.filter { it.getKind() == PrizeKind.CASH.name }.sumOf { it.getIssued() },
                        issuedTrophy = rows.filter { it.getKind() == PrizeKind.TROPHY.name }.sumOf { it.getIssued() },
                        issuedCredits = rows.filter { it.getKind() == PrizeKind.AI_CREDITS.name }.sumOf { it.getIssued() },
                        fallbacks = rows.sumOf { it.getFallbacks() },
                        paidUsd = rows.fold(BigDecimal.ZERO) { acc, row -> acc.add(row.getPaidUsd() ?: BigDecimal.ZERO) },
                        creditsGranted = rows.sumOf { it.getCredits() ?: 0L },
                    )
                },
        )
    }

    private fun find(campaignId: Long): PromotionCampaign =
        campaignRepository.findById(campaignId).orElse(null) ?: throw ApiException(HttpStatus.NOT_FOUND, "No such promotion")

    private fun locked(campaignId: Long): PromotionCampaign {
        val _ = find(campaignId)

        return checkNotNull(campaignRepository.findCampaignForUpdate(campaignId))
    }

    /** The whole campaign, as one 400 naming the first thing wrong with it. */
    internal fun validate(request: PromotionCampaignRequest) {
        PromotionRuleCodec.requireValid {
            require(request.name.isNotBlank()) { "A promotion needs a name" }
            require(request.endsAt > request.startsAt) { "A promotion must end after it starts" }
            require(request.wageringMultiplier in 0..MAX_WAGERING) { "wageringMultiplier must be between 0 and $MAX_WAGERING" }
            require(request.bonusExpiryDays in 1..MAX_EXPIRY_DAYS) { "bonusExpiryDays must be between 1 and $MAX_EXPIRY_DAYS" }
            require(request.budgetUsd >= BigDecimal.ZERO) { "budgetUsd cannot be negative" }
            require(request.budgetUsd.stripTrailingZeros().scale() <= CENT_SCALE) { "budgetUsd is in whole cents" }
            (request.allowedCountries + request.blockedCountries).forEach {
                require(it.trim().length == 2 && it.trim().all(Char::isLetter)) { "$it is not an ISO country code" }
            }

            request.eligibility.validate()
            request.attempts.validate()
            request.prizes.forEach { it.validate() }
            require(request.prizes.map { it.tier }.toSet().size == request.prizes.size) { "Each tier is listed once" }

            val pawn =
                when (request.mechanic) {
                    PromotionMechanic.PAWN_PROMOTION -> requireNotNull(request.pawnPromotion) { "A Pawn Promotion campaign needs pawnPromotion" }
                }

            pawn.validate()

            val listed = request.prizes.map { it.tier }.toSet()

            pawn.promotionWeights
                .filter { it.value > 0 }
                .keys
                .forEach { require(it in listed) { "$it can be promoted to but has no prize line" } }

            require(pawn.steps.none { it.giftBps > 0 } || PrizeTier.GIFT in listed) { "Steps give gifts but there is no GIFT prize line" }
            require(request.prizes.none { it.kind == PrizeKind.CASH } || request.budgetUsd > BigDecimal.ZERO) {
                "A promotion paying cash needs a budget"
            }
        }
    }

    private fun joined(codes: List<String>): String =
        codes
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")

    private fun PromotionCampaign.toAdminDto(): AdminPromotionCampaignDto =
        AdminPromotionCampaignDto(
            id = id!!,
            name = name,
            description = description,
            artUrl = artUrl,
            status = status.name,
            mechanic = mechanic,
            startsAt = startsAt.toEpochMilli(),
            endsAt = endsAt.toEpochMilli(),
            eligibility = eligibility,
            attempts = attempts,
            prizes = prizes,
            pawnPromotion = pawnPromotion,
            budgetUsd = budgetUsd,
            budgetUsedUsd = budgetUsedUsd,
            payoutType = payoutType,
            wageringMultiplier = wageringMultiplier,
            bonusExpiryDays = bonusExpiryDays,
            allowedCountries = allowedCountrySet.sorted(),
            blockedCountries = blockedCountrySet.sorted(),
            odds = PublishedOdds.of(pawnPromotion, prizes),
            activatedAt = activatedAt?.toEpochMilli(),
            closedAt = closedAt?.toEpochMilli(),
        )

    private companion object {
        const val MAX_WAGERING = 100
        const val MAX_EXPIRY_DAYS = 365
        const val CENT_SCALE = 2

        private val log = LoggerFactory.getLogger(PromotionAdminService::class.java)
    }
}
