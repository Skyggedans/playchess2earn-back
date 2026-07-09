package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.GameRoomReconciler
import org.springframework.stereotype.Component


/**
 * Implements the `game` module's room-reconcile port against LiveKit, so `game`
 * stays free of a dependency on `livekit` (inverting what would otherwise be a
 * module cycle — `livekit` already depends on `game`).
 */
@Component
class GameRoomReconcilerAdapter(
    private val liveKitService: LiveKitService,
) : GameRoomReconciler {
    override fun activeRoomNames(): List<String> = liveKitService.listActiveRoomNames()

    override fun stopRecording(gameId: String) = liveKitService.stopRecordingForGame(gameId)

    override fun deleteRoom(gameId: String) = liveKitService.deleteGameRoom(gameId)
}
