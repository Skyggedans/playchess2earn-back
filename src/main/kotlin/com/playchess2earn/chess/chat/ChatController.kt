package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.ChatMessageDto
import com.playchess2earn.chess.shared.web.EventMessageDto
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.messaging.handler.annotation.SendTo
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Controller


@Controller
class ChatController(
    private val socket: SimpMessagingTemplate,
    private val chatService: ChatService,
) {
    @MessageMapping("/message/event")
    @SendTo("/topic/event")
    fun messageEvent(@Payload message: EventMessageDto): EventMessageDto = message

    @MessageMapping("/message/chat/private/{username}")
    fun messagePrivateChat(
        authentication: Authentication,
        @DestinationVariable("username") username: String,
        @Payload message: ChatMessageDto
    ) {
        val message = message.copy(
            username = authentication.name
        )

        socket.convertAndSend(String.format("/topic/message/chat/private/%s", username), message)
    }

    @MessageMapping("/game/{gameId}/chat")
    fun gameChat(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload message: ChatMessageDto
    ) {
        chatService.sendGameMessage(
            authentication,
            gameId,
            message.message.orEmpty(),
            message.replyToId
        )
    }

    @MessageMapping("/tournament/{tournamentId}/chat")
    fun tournamentChat(
        authentication: Authentication,
        @DestinationVariable("tournamentId") tournamentId: String,
        @Payload message: ChatMessageDto
    ) {
        chatService.sendTournamentMessage(
            authentication,
            tournamentId,
            message.message.orEmpty(),
            message.replyToId
        )
    }

    @MessageMapping("/game/{gameId}/chat/spectators")
    fun spectatorChat(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload message: ChatMessageDto
    ) {
        chatService.sendSpectatorMessage(
            authentication,
            gameId,
            message.message.orEmpty(),
            message.replyToId
        )
    }
}
