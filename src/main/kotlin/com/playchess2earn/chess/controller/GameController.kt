package com.playchess2earn.chess.controller

import com.playchess2earn.chess.dto.stomp.StompGameDto
import com.playchess2earn.chess.dto.stomp.StompGameInteractionDto
import com.playchess2earn.chess.dto.stomp.StompGameMoveDto
import com.playchess2earn.chess.exception.GameException
import com.playchess2earn.chess.exception.GameExceptionDto
import com.playchess2earn.chess.service.GameService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageExceptionHandler
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/game")
class GameController(
    @Autowired private val socket: SimpMessagingTemplate,
    @Autowired private val gameService: GameService,
) {

    @GetMapping("/{gameId}")
    fun getGame(@PathVariable gameId: String?): StompGameDto? = gameId?.let { gameService.getGameDto(it) }

    @MessageMapping("/game/move/{gameId}")
    fun move(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload gameMoveDto: StompGameMoveDto,
    ) {
        gameService.move(authentication, gameId, gameMoveDto)
    }

    @MessageMapping("/game/interaction/{gameId}")
    fun interaction(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload interactionDto: StompGameInteractionDto,
    ) {
        gameService.processInteraction(authentication, gameId, interactionDto)
    }

    @MessageExceptionHandler
    fun gameException(gameException: GameException) {
        socket.convertAndSend(
            gameException.destination,
            GameExceptionDto(
                gameException.code,
                gameException.message,
                gameException.game
            )
        )
    }
}