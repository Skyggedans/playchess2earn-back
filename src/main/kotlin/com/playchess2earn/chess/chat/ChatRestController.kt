package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.ChatReportCreateDto
import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/chat")
class ChatRestController(
    private val chatService: ChatService,
    private val chatReportService: ChatReportService,
) {
    @GetMapping("/game/{gameId}")
    fun getGameHistory(
        @PathVariable gameId: String,
    ): List<StompChatMessageDto> = chatService.getGameHistory(gameId)

    @GetMapping("/game/{gameId}/spectators")
    fun getSpectatorHistory(
        @PathVariable gameId: String,
    ): List<StompChatMessageDto> = chatService.getSpectatorHistory(gameId)

    /**
     * The arena room's history — the reliable snapshot on load, before the live
     * messages start arriving over STOMP. Public, like the tournament page it
     * sits on.
     */
    @GetMapping("/tournament/{tournamentId}")
    fun getTournamentHistory(
        @PathVariable tournamentId: String,
    ): List<StompChatMessageDto> = chatService.getTournamentHistory(tournamentId)

    /**
     * Report a message to the Tribunal.
     *
     * Needs no `WebSecurityConfig` rule: it falls through to the `anyRequest`
     * authenticated default, which is the intent — reading a room is public,
     * accusing somebody in it is not.
     */
    @PostMapping("/report")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun report(
        authentication: Authentication,
        @Valid @RequestBody report: ChatReportCreateDto,
    ) {
        chatReportService.report(authentication, report.messageId, report.reason)
    }
}
