package com.playchess2earn.chess.game

import com.playchess2earn.chess.livekit.LiveKitService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

data class ReconcileSummary(val roomsReconciled: Int, val roomsFailed: Int)

data class CleanupResult(val abandon: AbandonSummary, val reconcile: ReconcileSummary)

/**
 * Orchestrates stale-game cleanup. Kept separate from GameService because the
 * reconcile step depends on LiveKitService, and GameService is deliberately
 * decoupled from it (LiveKit calls go through after-commit events).
 */
@Service
class StaleGameCleanupService(
    private val gameService: GameService,
    private val gameRepository: GameRepository,
    private val liveKitService: LiveKitService,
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

        liveKitService.listActiveRoomNames().forEach { roomName ->
            val game = gameRepository.findById(roomName).orElse(null)

            if (game != null && game.status.isInProgress) return@forEach

            try {
                liveKitService.stopRecordingForGame(roomName)
                liveKitService.deleteGameRoom(roomName)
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
