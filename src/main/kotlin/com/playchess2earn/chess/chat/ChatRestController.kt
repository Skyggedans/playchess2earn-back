package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController


@RestController
@RequestMapping("/chat")
class ChatRestController(
    private val chatService: ChatService
) {
    @GetMapping("/game/{gameId}")
    fun getGameHistory(@PathVariable gameId: String): List<StompChatMessageDto> =
        chatService.getGameHistory(gameId)

    @GetMapping("/game/{gameId}/spectators")
    fun getSpectatorHistory(@PathVariable gameId: String): List<StompChatMessageDto> =
        chatService.getSpectatorHistory(gameId)

    /**
     * The arena room's history — the reliable snapshot on load, before the live
     * messages start arriving over STOMP. Public, like the tournament page it
     * sits on.
     */
    @GetMapping("/tournament/{tournamentId}")
    fun getTournamentHistory(@PathVariable tournamentId: String): List<StompChatMessageDto> =
        chatService.getTournamentHistory(tournamentId)
}
