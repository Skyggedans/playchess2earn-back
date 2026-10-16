package com.playchess2earn.chess.tournament

import java.math.BigDecimal

/**
 * Where one player finished in a settled event, and what that place paid.
 *
 * In the root package for the reason [SponsorTournamentRow] is: `sponsor`
 * reads it, to decide whether a brand may ask this player to be named as a
 * winner (EG-604), without either module learning the other's DTOs.
 *
 * Not [TournamentPrizePlace], which is a place on the prize ladder an event
 * offers; this is the place one player holds once the money has moved. Only
 * ever built for a paid place: [prize] is above zero and the event has
 * settled, so [place] is final.
 */
data class TournamentPlayerPrize(
    val place: Int,
    val prize: BigDecimal,
)
