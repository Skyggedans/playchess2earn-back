package com.playchess2earn.chess.tournament

/**
 * How a tournament's prize pool is funded.
 *
 * [FREE] moves no money at all — points and rating only. [FUNDED] is the
 * organizer depositing a guaranteed prize fund up front, so entry is free for
 * players; that fund is never raked, because the lobby already advertised the
 * number. [PAID_ENTRY] builds the pool from entry fees, and the rake comes off
 * the entries.
 *
 * Sponsorship is deliberately NOT a fourth value: a sponsor contribution is
 * additive on top of any of these three (see [Tournament.sponsorAmount]).
 */
enum class TournamentPrizeModel {
    FREE,
    FUNDED,
    PAID_ENTRY,
    ;

    /** Whether real money is involved, and so whether escrow applies. */
    val hasMoney: Boolean
        get() = this != FREE

    /** Whether players pay to enter. */
    val chargesEntry: Boolean
        get() = this == PAID_ENTRY
}
