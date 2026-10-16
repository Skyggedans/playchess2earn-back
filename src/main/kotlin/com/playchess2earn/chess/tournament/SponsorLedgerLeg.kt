package com.playchess2earn.chess.tournament

/**
 * One of a brand's funded events, as its money statement needs it: whose
 * balance held the boost, and whether that balance held anything else here.
 *
 * In the root package for the reason [SponsorTournamentRow] is: `sponsor`
 * reads it without either module learning the other's DTOs.
 *
 * [mixed] is true when [funderUserId] also put their own money on this event —
 * the organizer's guaranteed fund, or an entry. The ledger keeps one escrow
 * per person per event, so their release at settlement carries both kinds of
 * money and their charge may read `TOURNAMENT_LOSS` rather than
 * `SPONSORSHIP_SPEND`; the statement cannot split either row, and says so.
 */
data class SponsorLedgerLeg(
    val tournamentId: String,
    val name: String,
    val funderUserId: Long,
    val mixed: Boolean,
)
