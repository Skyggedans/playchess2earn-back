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

    /** Funded and running. The event set is frozen. */
    LIVE,

    /** Every attached event has settled. */
    COMPLETED,

    /** Withdrawn before or during the run; all remaining escrow released. */
    CANCELLED,
    ;

    val isEditable: Boolean get() = this == DRAFT
}
