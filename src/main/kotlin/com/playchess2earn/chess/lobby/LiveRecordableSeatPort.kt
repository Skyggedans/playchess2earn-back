package com.playchess2earn.chess.lobby

/**
 * The half of "does this player already hold a Full seat" (GR-PRES-18) that
 * only the `game` module can answer: whether they sit at a recorded board that
 * is being played.
 *
 * A port, so that [FullSeatGuard] can ask without `lobby` depending on `game`.
 * The edge `game → lobby` already exists, so the adapter lives in `game` and
 * the dependency keeps pointing the one way — the same inversion as
 * `GameRoomReconciler`. A `fun interface`, so a test hands in
 * `LiveRecordableSeatPort { false }`.
 */
fun interface LiveRecordableSeatPort {
    /**
     * Whether [userId] sits at a Full board outside tournaments that is being
     * played, or was accepted moments ago and still waits for its game.
     */
    fun seatedAtLiveRecordableBoard(userId: Long): Boolean
}
