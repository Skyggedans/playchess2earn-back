package com.playchess2earn.chess.sponsor

/**
 * What a brand sells, and whether we will carry it.
 *
 * **This is compliance gate 1 of the design's five.** Gates 1-3 ship: this
 * table; the event class ([SponsorGates]: a youth event takes only an
 * [SponsorCategoryPolicy.ALLOWED] brand and no money missions); and play
 * integrity (every [MissionTemplate] is [MissionIntegrity.NON_PLAY] or
 * [MissionIntegrity.OFF_BOARD], a closed set). Gate 4, a winner's consent
 * before a brand names them, ships with the media consents (EG-604). Gate 5,
 * money, is enforced by the escrow path itself. Read this as a static policy
 * table, not as a live compliance engine — it knows nothing about the viewer's
 * jurisdiction or their age. What it says about an event, it says through
 * [SponsorGates], and only about one the organizer marked as a youth event.
 *
 * Adding a value REQUIRES a Flyway migration widening the `sponsors.category`
 * CHECK constraint.
 */
enum class SponsorCategory(val policy: SponsorCategoryPolicy) {
    AVIATION_TRAVEL(SponsorCategoryPolicy.ALLOWED),
    TECH(SponsorCategoryPolicy.ALLOWED),
    RETAIL(SponsorCategoryPolicy.ALLOWED),
    FINANCE(SponsorCategoryPolicy.ALLOWED),
    EDUCATION(SponsorCategoryPolicy.ALLOWED),
    MEDIA(SponsorCategoryPolicy.ALLOWED),
    GAMING(SponsorCategoryPolicy.ALLOWED),
    SPORTS(SponsorCategoryPolicy.ALLOWED),
    FOOD_DRINK(SponsorCategoryPolicy.ALLOWED),
    OTHER(SponsorCategoryPolicy.ALLOWED),

    /**
     * A gambling brand on a platform that already carries money play is the one
     * adjacency a regulator reads first. Restricted rather than blocked because
     * the call is jurisdictional and a human makes it.
     */
    BETTING(SponsorCategoryPolicy.RESTRICTED),

    /** Age-gated goods, and we do not know the viewer's age. */
    ALCOHOL(SponsorCategoryPolicy.RESTRICTED),

    TOBACCO(SponsorCategoryPolicy.BLOCKED),

    /**
     * An unverified token or exchange. Blocked outright: the brand would be
     * borrowing our prize-fund escrow as proof of its own solvency.
     */
    CRYPTO_UNVERIFIED(SponsorCategoryPolicy.BLOCKED),
}

/** What [SponsorCategory] permits. */
enum class SponsorCategoryPolicy {
    /** Every placement is open to it. */
    ALLOWED,

    /** May be verified by hand, and only by hand. Never self-serve, and never on a youth event. */
    RESTRICTED,

    /** Never carried, whatever a reviewer thinks. */
    BLOCKED,
}
