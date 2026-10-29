package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.shared.security.UserPrincipal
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
     * Recording status + presigned mp4 URL (when COMPLETED) of the round the
     * game is on. Signed-in only, and 403 unless the caller is an admin or
     * sits on the panel of an open case about that round ([RecordingAccess]).
     * Returns 404 if the game has no recording row (non-recordable or never
     * started).
     */
    @GetMapping("/game/{gameId}/recording")
    fun getRecording(
        authentication: Authentication,
        @PathVariable gameId: String,
    ): ResponseEntity<RecordingDto> {
        val dto =
            recordingService.getRecordingForGame(gameId, authentication.principal as UserPrincipal)
                ?: return ResponseEntity.notFound().build()

        return ResponseEntity.ok(dto)
    }

    /** One round's recording, to the same audience as [getRecording]. */
    @GetMapping("/game/{gameId}/rounds/{roundNumber}/recording")
    fun getRoundRecording(
        authentication: Authentication,
        @PathVariable gameId: String,
        @PathVariable roundNumber: Int,
    ): ResponseEntity<RecordingDto> {
        val dto =
            recordingService.getRecordingForRound(gameId, roundNumber, authentication.principal as UserPrincipal)
                ?: return ResponseEntity.notFound().build()

        return ResponseEntity.ok(dto)
    }
}
