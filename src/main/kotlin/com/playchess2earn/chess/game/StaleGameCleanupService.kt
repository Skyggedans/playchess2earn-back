package com.playchess2earn.chess.game

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

data class ReconcileSummary(val roomsReconciled: Int, val roomsFailed: Int)

data class CleanupResult(val abandon: AbandonSummary, val reconcile: ReconcileSummary)

/**
 * Orchestrates stale-game cleanup. Kept separate from GameService because the
 * reconcile step needs the video layer, and GameService is deliberately
 * decoupled from it (LiveKit calls go through after-commit events). Reaches the
 * video rooms through the [GameRoomReconciler] port so `game` doesn't depend on
 * `livekit` (the adapter lives in `livekit`, which already depends on `game`).
 */
@Service
class StaleGameCleanupService(
    private val gameService: GameService,
    private val gameRepository: GameRepository,
    private val roomReconciler: GameRoomReconciler,
    private val props: StaleGameProperties,
) {
    private val log = LoggerFactory.getLogger(StaleGameCleanupService::class.java)

    /** Abandon stale in-progress games, then reconcile orphaned LiveKit rooms. */
    fun cleanup(): CleanupResult {
        val abandon = gameService.abandonStaleGames(props.abandonAfter)
        val reconcile = reconcileLiveKitRooms()

        return CleanupResult(abandon, reconcile)
    }

    /**
     * Stop egress and delete LiveKit rooms whose game is already terminal in the
     * DB (or absent) — cleans up resources orphaned by out-of-band status edits.
     * Only touches rooms that are actually live; never changes DB status.
     */
    fun reconcileLiveKitRooms(): ReconcileSummary {
        var reconciled = 0
        var failed = 0

        roomReconciler.activeRoomNames().forEach { roomName ->
            val game = gameRepository.findById(roomName).orElse(null)

            if (game != null && game.status.isInProgress) return@forEach

            try {
                roomReconciler.stopRecording(roomName)
                roomReconciler.deleteRoom(roomName)
                reconciled++
            } catch (e: Exception) {
                failed++
                log.warn("Failed to reconcile LiveKit room {}: {}", roomName, e.message)
            }
        }

        log.info("LiveKit reconcile: reconciled={}, failed={}", reconciled, failed)

        return ReconcileSummary(reconciled, failed)
    }
}
