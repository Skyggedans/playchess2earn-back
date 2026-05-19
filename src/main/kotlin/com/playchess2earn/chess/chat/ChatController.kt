package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.ChatMessageDto
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.shared.web.EventMessageDto
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.UserService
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
    private val gameService: GameService,
    private val userService: UserService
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
    fun lobbyChatPlayers(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload message: ChatMessageDto
    ) {
        val user = userService.getAuthenticatedUser(authentication)
        val gameDto = gameService.getGame(gameId)

        if (gameDto.whitePlayerNickname != user.nickname && gameDto.blackPlayerNickname != user.nickname) {
            throw ChatException(StompErrorCode.USER_NOT_IN_GAME, "No access to chat", gameId)
        }

        val message = message.copy(
            username = authentication.name
        )

        socket.convertAndSend(String.format("/topic/message/chat/game/%s/players", gameId), message)
    }

    @MessageMapping("/message/chat/game/{gameId}/spectators")
    fun lobbyChatSpectators(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload message: ChatMessageDto
    ) {
        val message = message.copy(
            username = authentication.name
        )

        socket.convertAndSend(
            String.format("/topic/message/chat/game/%s/spectators", gameId),
            message
        )
    }
}