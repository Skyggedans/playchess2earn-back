package com.playchess2earn.chess.game


/**
 * Room-cleanup operations the stale-game sweep needs from the video layer. The
 * LiveKit rooms/egress live in the `livekit` module; this port lets the `game`
 * module tear down orphaned rooms without depending on `livekit` (the
 * implementing adapter lives in `livekit`, which already depends on `game`, so
 * the edge points the right way — same inversion as UserGameStatsProvider).
 * All operations are idempotent and best-effort.
 */
interface GameRoomReconciler {
    /** Names (== game ids) of every currently-live video room. */
    fun activeRoomNames(): List<String>

    /** Stop any active recording egress for the game. */
    fun stopRecording(gameId: String)

    /** Delete the game's video room. */
    fun deleteRoom(gameId: String)
}
