package com.playchess2earn.chess.livekit

import io.livekit.server.WebhookReceiver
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
) {
    private val log = LoggerFactory.getLogger(LiveKitWebhookController::class.java)

    @PostMapping(consumes = ["application/webhook+json", "application/json"])
    fun receive(
        @RequestBody body: String,
        @RequestHeader(HttpHeaders.AUTHORIZATION, required = false) authHeader: String?,
    ): ResponseEntity<Void> {
        val event = try {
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

            else -> {
                // room_started, room_finished, participant_joined/left, track_*, etc.
                // Not yet consumed.
                log.debug("Ignoring LiveKit event: {}", event.event)
            }
        }

        return ResponseEntity.ok().build()
    }
}
