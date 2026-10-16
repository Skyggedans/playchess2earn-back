package com.playchess2earn.chess.sponsor

/**
 * How a campaign stands at one of the five compliance gates (EG-605), as its
 * page reads them out: one of these per gate, in gate order.
 *
 * Never persisted — computed on the detail read from the same rows the gates
 * themselves refuse on: the brand's category ([SponsorCategory]), the youth
 * rule ([SponsorGates]) and the billing member's balance. Gates 3 and 4 have
 * nothing to compute. Every mission template is non-play or off-board, a
 * closed set, and a winner is always asked before a brand names them, so the
 * brand is always told it has to wait for that.
 *
 * Each code belongs to one gate and has one status, so neither can be paired
 * with the wrong one. Like [SponsorCampaignBlocker], no copy travels with
 * them: the client words each code from its translations.
 */
enum class SponsorCampaignCheck(
    val gate: Int,
    val status: SponsorCheckStatus,
) {
    CATEGORY_ALLOWED(1, SponsorCheckStatus.PASS),

    /** Verified by hand, and kept off youth events. */
    CATEGORY_RESTRICTED(1, SponsorCheckStatus.WARN),
    CATEGORY_BLOCKED(1, SponsorCheckStatus.BLOCK),

    EVENT_CLASS_OK(2, SponsorCheckStatus.PASS),

    /** A youth event and a mission that pays money, in one campaign. */
    YOUTH_MONEY_MISSION(2, SponsorCheckStatus.BLOCK),

    /** A youth event, and the brand's category is not carried for all ages. */
    YOUTH_CATEGORY(2, SponsorCheckStatus.BLOCK),

    INTEGRITY_OK(3, SponsorCheckStatus.PASS),

    WINNERS_OPT_IN(4, SponsorCheckStatus.WARN),

    /** A draft: the billing member's balance covers the fee, the missions and the prize boosts. */
    ESCROW_COVERED(5, SponsorCheckStatus.PASS),

    /**
     * Funded at launch: the fee and missions were held then. For a campaign
     * that has closed since, that hold has been settled. A campaign never
     * launched is read as a draft, whatever its status.
     */
    ESCROW_HELD(5, SponsorCheckStatus.PASS),

    /**
     * A draft whose fee and missions are covered and its prize boosts are not.
     * Not a blocker: a boost is held per event as the event is created, not
     * at the launch.
     */
    BOOSTS_NOT_COVERED(5, SponsorCheckStatus.WARN),

    /** Brand money is switched off, so nothing is held at all. */
    MONEY_OFF(5, SponsorCheckStatus.WARN),

    /** The launch blocker of the same name, seen from the gate. */
    FEE_NOT_COVERED(5, SponsorCheckStatus.BLOCK),

    /** Nobody's balance to hold the fee on. */
    NO_BILLING_MEMBER(5, SponsorCheckStatus.BLOCK),
}

/** How a [SponsorCampaignCheck] reads: fine, worth knowing, or in the way. */
enum class SponsorCheckStatus {
    PASS,
    WARN,
    BLOCK,
}
