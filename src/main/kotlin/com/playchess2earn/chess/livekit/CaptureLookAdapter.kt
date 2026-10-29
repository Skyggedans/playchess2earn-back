package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.CaptureBoard
import com.playchess2earn.chess.game.CaptureLookPort
import com.playchess2earn.chess.game.GameCaptureProperties
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.lobby.CaptureSource
import com.playchess2earn.chess.lobby.SeatCaptureService
import livekit.LivekitModels.ParticipantInfo
import livekit.LivekitModels.TrackSource
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Implements the `game` module's capture-look port against the game's LiveKit
 * room (GR-PRES-17, EG-639), so `game` stays free of a dependency on `livekit`
 * — `livekit` already depends on `game`, the same inversion as
 * [GameRoomReconcilerAdapter].
 *
 * A seat is lapsed when a source it must keep live
 * ([SeatCaptureService.requiredSources]) is not among the tracks its own
 * player identity has published and not muted. A muted microphone is as
 * missing as an unpublished one; LiveKit sends no webhook for a mute, so this
 * look is what sees it.
 *
 * No seat is judged on a room the rule cannot be applied to: a round whose
 * recording is not running, or a room LiveKit cannot list, answers null, and
 * the caller stands every lapse down. A round whose room or egress never came
 * up keeps its FAILED or absent recording row, which is the flag the case
 * panel reads.
 */
@Component
class CaptureLookAdapter(
    private val liveKitService: LiveKitService,
    private val recordingRepository: GameRecordingRepository,
    private val seatCapture: SeatCaptureService,
    private val capture: GameCaptureProperties,
) : CaptureLookPort {
    override fun lapsedSides(board: CaptureBoard): Set<GameSide>? {
        val startedAt =
            recordingRepository
                .findByGameIdAndRoundNumber(board.gameId, board.roundNumber)
                ?.takeIf { it.status == RecordingStatus.RECORDING }
                ?.recordingStartedAt
                ?: return null

        // The start window is counted from the round's own recording start, so
        // nobody is judged before the recorder is there to see them.
        if (Instant.now().isBefore(startedAt.plus(capture.startWindow))) return emptySet()

        val participants =
            try {
                liveKitService.listParticipants(board.gameId)
            } catch (e: LiveKitException) {
                log.warn("The room of game {} could not be listed, so no seat is judged: {}", board.gameId, e.message)

                return null
            }

        return GameSide.entries.filterTo(mutableSetOf()) { side ->
            val userId = if (side == GameSide.WHITE) board.whiteUserId else board.blackUserId

            !liveSources(participants, userId).containsAll(seatCapture.requiredSources(board.gameId, userId))
        }
    }

    /**
     * The sources [userId]'s seat has live in the room: published under their
     * own player identity and not muted. A spectator's tracks, or anyone
     * else's, never stand in for a player's.
     */
    private fun liveSources(
        participants: List<ParticipantInfo>,
        userId: Long,
    ): Set<CaptureSource> {
        val identity = playerIdentity(userId)

        return participants
            .filter { it.identity == identity }
            .flatMap { it.tracksList }
            .filterNot { it.muted }
            .mapNotNullTo(mutableSetOf()) { it.source.captureSource() }
    }

    /**
     * The capture source a track counts as; null for every other source, a
     * screen's own audio included.
     */
    private fun TrackSource.captureSource(): CaptureSource? =
        when (this) {
            TrackSource.CAMERA -> CaptureSource.CAMERA
            TrackSource.MICROPHONE -> CaptureSource.MICROPHONE
            TrackSource.SCREEN_SHARE -> CaptureSource.SCREEN_SHARE
            else -> null
        }

    private companion object {
        private val log = LoggerFactory.getLogger(CaptureLookAdapter::class.java)
    }
}
