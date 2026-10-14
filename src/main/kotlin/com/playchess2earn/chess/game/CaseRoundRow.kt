package com.playchess2earn.chess.game

import java.math.BigDecimal

/**
 * One round of a game, as the Tribunal archive names the game a case is about
 * (EG-576): who sat where in that round, the lobby's time control and stake,
 * and when the round ended.
 *
 * At the module root, like [SettledGameParties], so `tribunal` reads scalars
 * rather than the game graph. [timeBase] and [timeIncrement] are the lobby's,
 * in the units the game history reports them in; [playedAt] is epoch millis.
 */
interface CaseRoundRow {
    val gameId: String
    val roundNumber: Int
    val whiteNickname: String?
    val blackNickname: String?
    val timeBase: Int
    val timeIncrement: Int
    val stake: BigDecimal
    val playedAt: Long
}
