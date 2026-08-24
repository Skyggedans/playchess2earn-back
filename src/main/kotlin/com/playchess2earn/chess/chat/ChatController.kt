package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.ChatMessageDto
import com.playchess2earn.chess.shared.web.EventMessageDto
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.messaging.handler.annotation.SendTo
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Controller


@Controller
class ChatController(
    private val chatService: ChatService,
    private val directMessageService: DirectMessageService,
) {
    @MessageMapping("/message/event")
    @SendTo("/topic/event")
    fun messageEvent(@Payload message: EventMessageDto): EventMessageDto = message

    /**
     * Post to a direct conversation.
     *
     * Membership is checked in the service rather than by a destination rule:
     * this is an `/app` send, which falls to `simpTypeMatchers(MESSAGE)
     * .hasAuthority("USER")`, and "is this thread yours" is a database question.
     * Delivery goes out on `/topic/user/{userId}/conversation/{id}`, which
     * inherits the existing own-destination rule — so a private thread needs no
     * new security rule at either end.
     */
    @MessageMapping("/conversation/{conversationId}/chat")
    fun directChat(
        authentication: Authentication,
        @DestinationVariable("conversationId") conversationId: Long,
        @Payload message: ChatMessageDto
    ) {
        directMessageService.sendDirectMessage(
            authentication,
            conversationId,
            message.message.orEmpty(),
            message.replyToId
        )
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
