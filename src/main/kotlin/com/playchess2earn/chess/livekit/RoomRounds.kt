package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.Game

/*
 * Where a board stands against the round a LiveKit event names (EG-546).
 *
 * Every round of a rematch series plays in one room, named after the game,
 * and a room event can run long after it was published: Modulith resubmits
 * one whose replica stopped before marking it done (EG-510), five minutes or
 * more later. So the board is read when the event is handled, and an event
 * acts only on the round it names.
 */

/** Round [roundNumber] is the one being played. */
internal fun Game.isPlaying(roundNumber: Int): Boolean = currentRoundNumber == roundNumber && status.isInProgress

/** Round [roundNumber] has ended, and no later round has begun. */
internal fun Game.hasEnded(roundNumber: Int): Boolean = currentRoundNumber == roundNumber && !status.isInProgress
