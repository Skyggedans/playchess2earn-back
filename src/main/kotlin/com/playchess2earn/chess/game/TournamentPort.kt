package com.playchess2earn.chess.game

/**
 * Tells the arena that one of its games ended.
 *
 * Declared here, in the consumer, with the implementing adapter in the
 * `tournament` module — which already depends on `game`, so the edge points the
 * right way and no module cycle forms. Same inversion as [TrophyPort],
 * [ReferralPort] and [ReputationPort].
 *
 * Deliberately a synchronous port rather than an application-module event:
 * arena scoring has to be atomic with the game result. The pairing tick fires
 * every second, and a player whose points and streak flag are not yet written
 * would be re-paired and then scored at the wrong multiplier on their very next
 * game. The adapter is fail-soft, and the tournament's own stale sweep
 * reconciles anything it swallowed.
 */
interface TournamentPort {
    /**
     * [winnerUserId] null with [isVoid] false is a draw. [isVoid] is a game that
     * produced no result the arena can score — aborted, or abandoned before
     * either side could be credited.
     *
     * [absentUserId] is the player who lost the pairing for want of a first
     * move (GR-ROUND-10), null for every other ending. The arena takes them
     * out of its pairing pool until they say they are back (GR-ROUND-12).
     */
    fun recordGameFinished(
        gameId: String,
        winnerUserId: Long?,
        isVoid: Boolean,
        absentUserId: Long? = null,
    )
}
