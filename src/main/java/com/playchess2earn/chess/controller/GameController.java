package com.playchess2earn.chess.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.playchess2earn.chess.dto.stomp.StompGameDto;
import com.playchess2earn.chess.dto.stomp.StompGameInteractionDto;
import com.playchess2earn.chess.dto.stomp.StompGameMoveDto;
import com.playchess2earn.chess.exception.GameException;
import com.playchess2earn.chess.exception.GameExceptionDto;
import com.playchess2earn.chess.service.GameService;

@RestController
@RequestMapping("/game")
public class GameController {

    @Autowired
    private SimpMessagingTemplate socket;

    @Autowired
    private GameService gameService;

    @GetMapping("/{gameId}")
    public StompGameDto getGame(@PathVariable String gameId) {
        return gameService.getGameDto(gameId);
    }

    @MessageMapping("/game/move/{gameId}")
    public void move(Authentication authentication,
            @DestinationVariable("gameId") String gameId,
            @Payload StompGameMoveDto gameMoveDto) {
        gameService.move(authentication, gameId, gameMoveDto);
    }

    @MessageMapping("/game/interaction/{gameId}")
    public void interaction(Authentication authentication,
            @DestinationVariable("gameId") String gameId,
            @Payload StompGameInteractionDto interactionDto) {
        gameService.processInteraction(authentication, gameId, interactionDto);
    }

    @MessageExceptionHandler
    public void gameException(GameException gameException) {
        socket.convertAndSend(gameException.getDestination(),
                new GameExceptionDto(gameException.getCode(), gameException.getMessage(), gameException.getGame()));
    }

}
