package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.GameHistoryDto
import com.playchess2earn.chess.game.dto.GameRoundDto
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/game")
class GameController(
    private val gameService: GameService,
) {
    @GetMapping("/history/{userId}")
    fun getUserHistory(
        @PathVariable userId: Long,
    ): List<GameHistoryDto> = gameService.getUserHistory(userId)

    @GetMapping("/{gameId}")
    fun getGame(
        @PathVariable gameId: String?,
    ): StompGameDto? = gameId?.let { gameService.getGame(it) }

    @GetMapping("/{gameId}/rounds")
    fun getRounds(
        @PathVariable gameId: String,
    ): List<GameRoundDto> = gameService.getRounds(gameId)

    @GetMapping("/{gameId}/rounds/{roundNumber}")
    fun getRound(
        @PathVariable gameId: String,
        @PathVariable roundNumber: Int,
    ): GameRoundDto = gameService.getRound(gameId, roundNumber)

    /**
     * Claims a win by abandonment once the opponent's grace window has run out.
     * Authenticated (it settles money) and idempotent — the scheduled sweep
     * settles the same game within the second, so a claim that arrives second
     * simply finds nothing left to do.
     */
    @PostMapping("/{gameId}/claim-forfeit")
    fun claimForfeit(
        authentication: Authentication,
        @PathVariable gameId: String,
    ) {
        gameService.claimDisconnectForfeit(authentication, gameId)
    }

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
