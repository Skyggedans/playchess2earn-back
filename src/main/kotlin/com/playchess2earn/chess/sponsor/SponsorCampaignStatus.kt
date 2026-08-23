package com.playchess2earn.chess.sponsor

/**
 * A campaign's life. Only [LIVE] is fully funded; that is the whole point of
 * the state — escrow must cover 100% of what the campaign promises before any
 * of it is advertised to a player.
 *
 * Adding a value REQUIRES a Flyway migration widening the
 * `sponsor_campaigns.status` CHECK constraint.
 */
enum class SponsorCampaignStatus {
    /** Being composed. Events may be attached and detached freely. */
    DRAFT,

    /**
     * Funded and running. Events may be attached while budget remains — they
     * are created one at a time and escrow their own boost as they are, so a
     * frozen set would mean funding events that do not exist yet. The rule that
     * actually keeps the promise honest is `committed <= budget`, and
     * `ck_sponsor_campaigns_committed` holds it in the database.
     */
    LIVE,

    /** Every attached event has settled. */
    COMPLETED,

    /** Withdrawn before or during the run; all remaining escrow released. */
    CANCELLED,
    ;

    val isEditable: Boolean get() = this == DRAFT

    /** Closed for good: no more events, no more money to move. */
    val isTerminal: Boolean get() = this == COMPLETED || this == CANCELLED
}
