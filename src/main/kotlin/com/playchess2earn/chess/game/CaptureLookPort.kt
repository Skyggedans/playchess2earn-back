package com.playchess2earn.chess.game

/**
 * One live board as the capture rule reads it (GR-PRES-17, EG-639): the room
 * (= game id = lobby id), the round being played, who sits where now.
 *
 * The seats are the round's own: a rematch swaps them ([Game.seats], EG-501).
 */
data class CaptureBoard(
    val gameId: String,
    val roundNumber: Int,
    val whiteUserId: Long,
    val blackUserId: Long,
)

/** This board as the capture rule reads it; null while a seat is empty. */
fun Game.captureBoard(): CaptureBoard? {
    val white = seats.whitePlayerId ?: return null
    val black = seats.blackPlayerId ?: return null

    return CaptureBoard(
        gameId = id,
        roundNumber = currentRoundNumber,
        whiteUserId = white,
        blackUserId = black,
    )
}

/**
 * What a Full game's room shows of each player's required capture, asked by
 * the capture sweep for its last look before it settles a lapse that ran out.
 *
 * A port because the room is the `livekit` module's and `livekit → game`
 * already exists: `game` asking `livekit` directly would close a cycle. The
 * adapter lives in `livekit`, so the edge points the way it already does, the
 * same inversion as [GameRoomReconciler].
 */
fun interface CaptureLookPort {
    /**
     * The seats of [board] whose required capture is down right now. Empty
     * inside the start window and for seats nothing is required of; null when
     * the rule cannot be applied at all — the room cannot be read, or the round
     * is not being recorded — which no player is blamed for (GR-PRES-17).
     */
    fun lapsedSides(board: CaptureBoard): Set<GameSide>?

    companion object {
        /**
         * Answers null: what a GameService built by hand sees, so it never
         * forfeits for capture.
         */
        val UNREADABLE: CaptureLookPort = CaptureLookPort { null }
    }
}
