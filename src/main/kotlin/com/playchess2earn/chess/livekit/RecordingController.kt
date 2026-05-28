package com.playchess2earn.chess.livekit

import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController


@RestController
class RecordingController(
    private val liveKitService: LiveKitService,
    private val recordingService: RecordingService,
) {
    /** Mint a LiveKit access token. Players publish, spectators subscribe-only. */
    @GetMapping("/game/{gameId}/recording/token")
    fun getToken(authentication: Authentication?, @PathVariable gameId: String): String {
        return liveKitService.createToken(authentication, gameId)
    }

    /**
     * Recording status + presigned mp4 URL (when COMPLETED). Returns 404 if
     * the game has no recording row (non-recordable or never started).
     */
    @GetMapping("/game/{gameId}/recording")
    fun getRecording(@PathVariable gameId: String): ResponseEntity<RecordingDto> {
        val dto = recordingService.getRecordingForGame(gameId)
            ?: return ResponseEntity.notFound().build()

        return ResponseEntity.ok(dto)
    }

    @GetMapping("/game/{gameId}/rounds/{roundNumber}/recording")
    fun getRoundRecording(
        @PathVariable gameId: String,
        @PathVariable roundNumber: Int,
    ): ResponseEntity<RecordingDto> {
        val dto = recordingService.getRecordingForRound(gameId, roundNumber)
            ?: return ResponseEntity.notFound().build()

        return ResponseEntity.ok(dto)
    }
}
