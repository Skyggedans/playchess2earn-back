package com.playchess2earn.chess.sponsor

/**
 * Why a campaign cannot be launched or closed right now.
 *
 * Never persisted — computed per request from the same predicates that make
 * [SponsorCampaignService.launch] and [SponsorCampaignService.cancel] throw.
 * That sameness is the point: a disabled button and a 409 must never disagree
 * about whether an action is possible, and the only way to guarantee that is
 * for one set of `if`s to answer both questions.
 *
 * **No user-facing copy travels with these.** The client renders the sentence
 * from its own translations keyed on the name, the way `TournamentEligibility`
 * already does, so wording and server rules cannot drift apart across a
 * release.
 */
enum class SponsorCampaignBlocker {
    /** Already launched, or already closed. */
    NOT_DRAFT,

    /** The brand is not verified, or its category is one we do not carry. */
    BRAND_CANNOT_SPEND,

    NO_BUDGET,
    BUDGET_ABOVE_MAX,

    /**
     * Prize boosts plus missions come to less than the campaign's package
     * starts at (`SponsorPackage.minBudget`).
     */
    BELOW_PACKAGE_MINIMUM,

    /**
     * An attached youth event and a mission that pays money (EG-602).
     *
     * Each half is refused as it is added, so this is the backstop for a
     * draft that came by both some other way. See [SponsorGates].
     */
    YOUTH_MONEY_MISSION,

    /**
     * A campaign without a term whose every event has already run (EG-605).
     *
     * Launched, it would be closed by the hourly sweep within the hour — a
     * campaign without a term closes once everything it holds has settled —
     * and its missions would end with it, a launch the brand paid for dying
     * quietly. Only a package with no `periodDays`: a term keeps a campaign
     * open until it ends, however its events went.
     */
    EVENTS_ALREADY_RUN,

    /** Nobody's balance to hold the fee on. */
    NO_BILLING_MEMBER,

    /** The billing member cannot cover the platform fee. */
    FEE_NOT_COVERED,

    ALREADY_CLOSED,

    /** At least one attached event has not settled yet. */
    EVENTS_STILL_RUNNING,

    /**
     * A mission carries sponsor-authored copy nobody has read.
     *
     * Launching would escrow money for a mission that cannot serve, so the
     * refusal is here rather than later and quieter.
     */
    QUIZ_NOT_REVIEWED,
}
