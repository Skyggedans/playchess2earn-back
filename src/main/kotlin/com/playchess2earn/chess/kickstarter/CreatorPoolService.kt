package com.playchess2earn.chess.kickstarter

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * The creator pool on today's data (EG-875): every creator's basis from their
 * tags' imported results, eligibility (approved, with a verified publication)
 * and the campaign's rules fed to [CreatorPoolCalculator].
 */
@Service
class CreatorPoolService(
    private val influencers: InfluencerRepository,
    private val publications: InfluencerPublicationRepository,
    private val tags: KickstarterRefTagRepository,
    private val results: KickstarterTagResultRepository,
    private val campaign: KickstarterCampaignService,
) {
    @Transactional(readOnly = true)
    fun preview(): CreatorPoolResult {
        val current = campaign.current()
        val verified = publications.findAllByVerifiedTrue().map { it.influencerId }.toSet()
        val resultsByTag = results.findAll().associateBy { it.tag }
        val tagsByInfluencer = tags.findAll().filter { it.influencerId != null }.groupBy { it.influencerId!! }

        val bases =
            influencers.findAll().map {
                val id = it.id!!
                val owned = tagsByInfluencer[id].orEmpty().mapNotNull { tag -> resultsByTag[tag.tag]?.toResult() }

                CreatorBasis(
                    influencerId = id,
                    basisCents = CreatorPoolCalculator.basisOf(owned, current.excludeMinimumTier),
                    isEligible = it.status == InfluencerStatus.APPROVED && id in verified,
                )
            }

        return CreatorPoolCalculator.calculate(
            collectedCents = current.collectedCents ?: 0,
            isSuccessful = current.status.isSuccessful,
            rules =
                CreatorPoolRules(
                    poolBasisPoints = current.poolBasisPoints,
                    payoutThresholdCents = current.payoutThresholdCents,
                    excludeMinimumTier = current.excludeMinimumTier,
                ),
            bases = bases,
        )
    }
}
