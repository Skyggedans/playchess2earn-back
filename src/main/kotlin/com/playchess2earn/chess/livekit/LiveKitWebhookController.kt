package com.playchess2earn.chess.livekit

import io.livekit.server.WebhookReceiver
import livekit.LivekitModels
import livekit.LivekitWebhook
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Receives LiveKit webhook events (`egress_started`, `egress_ended`, etc.).
 *
 * Authentication is provided by the JWT in the Authorization header — the
 * SDK's [WebhookReceiver] verifies the signature against the API secret and
 * the SHA-256 of the body. Spring Security permits the endpoint; the JWT
 * check happens here.
 *
 * The endpoint must respond 2xx quickly; LiveKit retries on non-2xx.
 */
@RestController
@RequestMapping("/webhooks/livekit")
class LiveKitWebhookController(
    private val webhookReceiver: WebhookReceiver,
    private val recordingService: RecordingService,
    private val cameraPresenceService: CameraPresenceService,
    private val recordingRepository: GameRecordingRepository,
) {
    private val log = LoggerFactory.getLogger(LiveKitWebhookController::class.java)

    @PostMapping(consumes = ["application/webhook+json", "application/json"])
    fun receive(
        @RequestBody body: String,
        @RequestHeader(HttpHeaders.AUTHORIZATION, required = false) authHeader: String?,
    ): ResponseEntity<Void> {
        val event =
            try {
                webhookReceiver.receive(body, authHeader)
            } catch (e: Exception) {
                log.warn("Rejected LiveKit webhook (auth/parse failure): {}", e.message)

                return ResponseEntity.status(401).build()
            }

        when (event.event) {
            "egress_started" -> {
                val info = event.egressInfo
                recordingService.markStarted(info)
            }

            "egress_updated" -> {
                // Progress pings (status transitions to ACTIVE etc.) — no-op for now.
                log.debug("egress_updated: {} status={}", event.egressInfo.egressId, event.egressInfo.status)
            }

            "egress_ended" -> {
                recordingService.markEnded(event.egressInfo)
            }

            // The camera is the one measure aimed at a player reading an engine
            // off a second screen, so whether it was actually on is evidence.
            // These events were previously logged and dropped, which is why a
            // denied camera could reach a COMPLETED recording containing no video.
            "track_published" -> {
                onCameraTrack(event) { gameId, round, identity ->
                    cameraPresenceService.markPublished(gameId, round, identity)
                }
            }

            "track_unpublished", "track_muted" -> {
                onCameraTrack(event) { gameId, round, identity ->
                    cameraPresenceService.markDark(gameId, round, identity)
                }
            }

            else -> {
                // room_started, room_finished, participant_joined/left, etc.
                log.debug("Ignoring LiveKit event: {}", event.event)
            }
        }

        return ResponseEntity.ok().build()
    }

    /**
     * Runs [action] for a camera track event that can be tied to a recorded round.
     *
     * Deliberately silent about everything it cannot place: microphone and screen
     * tracks, spectators, and rooms with no recording row. A webhook must answer
     * 2xx quickly or LiveKit retries it, so anything unexpected here is dropped
     * rather than raised.
     */
    private fun onCameraTrack(
        event: LivekitWebhook.WebhookEvent,
        action: (gameId: String, roundNumber: Int, identity: String) -> Unit,
    ) {
        if (event.track?.source != LivekitModels.TrackSource.CAMERA) return

        val gameId = event.room?.name?.takeIf { it.isNotBlank() } ?: return
        val identity = event.participant?.identity?.takeIf { it.isNotBlank() } ?: return
        val round = recordingRepository.findFirstByGameIdOrderByRoundNumberDesc(gameId)?.roundNumber ?: return

        try {
            action(gameId, round, identity)
        } catch (e: Exception) {
            log.warn("Cannot record camera presence for {} in {}: {}", identity, gameId, e.message)
        }
    }
}
