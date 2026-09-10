package com.playchess2earn.chess.spectator

import com.playchess2earn.chess.spectator.dto.StompGameAudienceDto
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController


@RestController
@RequestMapping("/spectators")
class SpectatorRestController(
    private val spectatorPresenceService: SpectatorPresenceService
) {
    /**
     * The current spectator list for [gameId], fetched over REST as the
     * reliable initial snapshot on (re)load — live updates then arrive over
     * the `/topic/game/{gameId}/spectators` STOMP topic.
     */
    @GetMapping("/game/{gameId}")
    fun getSpectators(@PathVariable gameId: String): StompGameAudienceDto =
        spectatorPresenceService.audience(gameId)
}
