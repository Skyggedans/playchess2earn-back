package com.playchess2earn.chess.sponsor

/**
 * What a mission pays with.
 *
 * Only [CASH] has machinery behind it. A raffle needs a draw that is fair and
 * auditable; a promo code needs per-player uniqueness, where a brand's code is
 * one static string today; a badge needs `TrophyKey` to stop being a closed
 * enum. The values exist from day one so the column and the DTO do not have to
 * change when they do, and the service refuses the other three until they mean
 * something — a reward type that silently pays nothing is worse than one that
 * is not offered.
 *
 * Adding a value REQUIRES a Flyway migration widening the
 * `sponsor_missions.reward_type` CHECK constraint.
 */
enum class MissionRewardType {
    CASH,
    RAFFLE,
    PROMO_CODE,
    BADGE,
    ;

    /** Whether this reward can be handed out at all today. */
    val isPayable: Boolean get() = this == CASH || this == PROMO_CODE

    /**
     * Whether it comes out of the campaign's money.
     *
     * A promo code does not: its ceiling is how many codes the brand pasted in,
     * so a code mission is finite without a budget behind it and never touches
     * escrow.
     */
    val consumesBudget: Boolean get() = this == CASH
}

/**
 * A mission's life inside its campaign.
 *
 * [EXHAUSTED] is derived rather than driven: a mission is exhausted when what
 * it has paid plus what it has promised reaches its budget. It is a stored
 * status all the same, because the card must be able to say "ended" without
 * recomputing a sum, and because a silent failure at claim time is the one
 * outcome the design rules out.
 *
 * Adding a value REQUIRES a Flyway migration widening the
 * `sponsor_missions.status` CHECK constraint.
 */
enum class SponsorMissionStatus {
    /** Being composed inside a draft campaign. Nothing is held.  */
    DRAFT,

    /** Funded and running. Claims may be created and paid. */
    ACTIVE,

    /** Budget fully committed. Visible, and honest about why. */
    EXHAUSTED,

    /** Its event is over, or it timed out. Unclaimed claims expire from here. */
    ENDED,

    /** Closed out; whatever was unspent went back. */
    REFUNDED,
    ;

    val isOpen: Boolean get() = this == ACTIVE

    val isTerminal: Boolean get() = this == ENDED || this == REFUNDED

    /**
     * Whether the budget is what stopped it (EG-629).
     *
     * Asked by the REST answer and by the push frame, which is why it is here
     * rather than written as `== EXHAUSTED` in both. An ENDED mission is also
     * over, but for a different reason and with a different sentence.
     */
    val hasRunOut: Boolean get() = this == EXHAUSTED
}

/**
 * Where one player stands on one mission, for one period.
 *
 * `HIDDEN` and `EXHAUSTED` from the design's state machine are deliberately
 * **not** values here: hidden means no row exists and the eligibility floor is
 * not met, and exhausted is a property of the mission, not of a player's claim.
 * Persisting either would mean writing a row for every player who is not
 * eligible — which is both enormous and exactly the information the anti-farm
 * floor exists to withhold.
 *
 * Adding a value REQUIRES a Flyway migration widening the
 * `sponsor_mission_claims.state` CHECK constraint.
 */
enum class MissionClaimState {
    /** Progress is being made; the bar is not full. */
    ACTIVE,

    /** The bar is full and the reward is committed, waiting to be claimed. */
    CLAIMABLE,

    /** Paid out of escrow. Terminal. */
    PAID,

    /** The window closed before it was claimed; the commitment went back. */
    EXPIRED,
    ;

    val isTerminal: Boolean get() = this == PAID || this == EXPIRED
}
