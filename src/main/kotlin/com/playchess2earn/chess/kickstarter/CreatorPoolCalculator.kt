package com.playchess2earn.chess.kickstarter

/** What Kickstarter attributed to one ref tag, in cents (EG-875). */
data class TagResult(
    val tag: String,
    val pledges: Int,
    val amountCents: Long,
    /** Pledges that failed to collect, already inside [amountCents]. */
    val droppedCents: Long = 0,
    /** The part of [amountCents] pledged at the cheapest reward tier. */
    val minTierCents: Long = 0,
    val droppedPledges: Int = 0,
    val minTierPledges: Int = 0,
)

/** One influencer's attributed pledges and whether they may be paid. */
data class CreatorBasis(
    val influencerId: Long,
    val basisCents: Long,
    /** Approved, with at least one verified publication. */
    val isEligible: Boolean,
)

data class CreatorPoolRules(
    /** 200 = 2% of the amount actually collected. */
    val poolBasisPoints: Int,
    val payoutThresholdCents: Long,
    val excludeMinimumTier: Boolean = false,
)

data class CreatorShare(
    val influencerId: Long,
    val basisCents: Long,
    val shareCents: Long,
    val isEligible: Boolean,
    val isBelowThreshold: Boolean,
)

data class CreatorPoolResult(
    val poolCents: Long,
    val totalBasisCents: Long,
    val shares: List<CreatorShare>,
    /** The pool less what is paid: rounding cents and shares under the threshold. */
    val remainderCents: Long,
)

/**
 * The creator pool (EG-875): a fixed share of what the campaign actually
 * collected — after pledges that failed to collect — split among eligible
 * creators in proportion to the pledges Kickstarter attributed to their tags.
 *
 * Integer cents throughout, every division rounding down, so no creator is
 * ever paid a cent more than their share; what rounding and the payout
 * threshold leave over is reported as [CreatorPoolResult.remainderCents]
 * rather than spread around. A campaign that did not succeed has no pool.
 */
object CreatorPoolCalculator {
    private const val BASIS_POINTS = 10_000L

    fun calculate(
        collectedCents: Long,
        isSuccessful: Boolean,
        rules: CreatorPoolRules,
        bases: List<CreatorBasis>,
    ): CreatorPoolResult {
        val pool = if (isSuccessful) Math.multiplyExact(collectedCents.coerceAtLeast(0), rules.poolBasisPoints.toLong()) / BASIS_POINTS else 0
        val total = bases.filter { it.isEligible }.sumOf { it.basisCents.coerceAtLeast(0) }

        val shares =
            bases.map {
                val raw =
                    if (!it.isEligible || total == 0L || it.basisCents <= 0) {
                        0L
                    } else {
                        // pool × basis fits a Long for any campaign up to ~$90M with
                        // a basis of the same order; multiplyExact refuses beyond.
                        Math.multiplyExact(pool, it.basisCents) / total
                    }

                val isBelowThreshold = raw > 0 && raw < rules.payoutThresholdCents

                CreatorShare(
                    influencerId = it.influencerId,
                    basisCents = it.basisCents,
                    shareCents = if (isBelowThreshold) 0 else raw,
                    isEligible = it.isEligible,
                    isBelowThreshold = isBelowThreshold,
                )
            }

        return CreatorPoolResult(
            poolCents = pool,
            totalBasisCents = total,
            shares = shares,
            remainderCents = pool - shares.sumOf { it.shareCents },
        )
    }

    /** An influencer's basis: their tags' pledges, less dropped ones and, when excluded, the cheapest tier. */
    fun basisOf(
        results: List<TagResult>,
        excludeMinimumTier: Boolean,
    ): Long =
        results
            .sumOf { it.amountCents - it.droppedCents - (if (excludeMinimumTier) it.minTierCents else 0) }
            .coerceAtLeast(0)
}
