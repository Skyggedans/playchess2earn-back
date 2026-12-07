package com.playchess2earn.chess.kickstarter

/** A pattern in a creator's numbers worth a second look before paying (EG-875). */
enum class CreatorActivityFlag {
    /** Over a quarter of their pledges failed to collect. */
    HIGH_DROPPED_SHARE,

    /** Over half of their pledges sit at the cheapest reward tier. */
    MOSTLY_MINIMUM_PLEDGES,

    /** Hundreds of clicks and not one sign-up or pledge. */
    CLICKS_WITHOUT_CONVERSION,
}

/**
 * The flags are hints for the admin, never a verdict: nothing is withheld
 * because of one. A sample under [MIN_PLEDGES] pledges or [MIN_CLICKS] clicks
 * is too small to mean anything and raises nothing.
 */
object CreatorActivityFlags {
    private const val MIN_PLEDGES = 10
    private const val MIN_CLICKS = 200
    private const val DROPPED_SHARE = 0.25
    private const val MINIMUM_TIER_SHARE = 0.5

    fun of(
        clicks: Long,
        subscriptions: Long,
        results: List<TagResult>,
    ): Set<CreatorActivityFlag> {
        val pledges = results.sumOf { it.pledges }
        val dropped = results.sumOf { it.droppedPledges }
        val minimum = results.sumOf { it.minTierPledges }

        return buildSet {
            if (pledges >= MIN_PLEDGES && dropped > pledges * DROPPED_SHARE) add(CreatorActivityFlag.HIGH_DROPPED_SHARE)

            if (pledges >= MIN_PLEDGES && minimum > pledges * MINIMUM_TIER_SHARE) add(CreatorActivityFlag.MOSTLY_MINIMUM_PLEDGES)

            if (clicks >= MIN_CLICKS && subscriptions == 0L && pledges == 0) add(CreatorActivityFlag.CLICKS_WITHOUT_CONVERSION)
        }
    }
}
