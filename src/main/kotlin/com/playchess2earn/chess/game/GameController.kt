package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController


@RestController
@RequestMapping("/game")
class GameController(
    private val gameService: GameService,
) {
    @GetMapping("/{gameId}")
    fun getGame(@PathVariable gameId: String?): StompGameDto? =
        gameId?.let { gameService.getGame(it) }

    @MessageMapping("/game/{gameId}/move")
    fun move(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload gameMoveDto: StompGameMoveDto,
    ) {
        gameService.move(authentication, gameId, gameMoveDto)
    }

    @MessageMapping("/game/{gameId}/interaction")
    fun interaction(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload interactionDto: StompGameInteractionDto,
    ) {
        gameService.processInteraction(authentication, gameId, interactionDto)
    }
}