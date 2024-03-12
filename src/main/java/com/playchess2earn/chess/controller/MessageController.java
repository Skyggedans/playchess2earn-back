package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.ChatMessage;
import com.playchess2earn.chess.dto.EventMessage;
import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.exception.MessageException;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.UserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.handler.annotation.SendTo;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;

@Slf4j
@Controller
public class MessageController {

    @Autowired
    private SimpMessagingTemplate socket;

    @Autowired
    private GameService gameService;

    @Autowired
    private UserService userService;

    @MessageMapping("/message/event")
    @SendTo("/topic/event")
    public EventMessage messageEvent(@Payload EventMessage message) {
        return message;
    }

    @MessageMapping("/message/chat/private/{username}")
    public void messagePrivateChat(Authentication authentication,
                                   @DestinationVariable("username") String username,
                                   @Payload ChatMessage message) {
        message.setUsername(authentication.getName());

        socket.convertAndSend(String.format("/topic/message/chat/private/%s", username), message);
    }

    @MessageMapping("/message/chat/game/{gameId}/players")
    public void lobbyChatPlayers(Authentication authentication,
                                 @DestinationVariable("gameId") String gameId,
                                 @Payload ChatMessage message) {
        User user = userService.getAuthenticationUser(authentication);
        GameDto game = gameService.getGameDto(gameId);
        if (!game.getWhitePlayerNickname().equals(user.getNickname()) &&
                !game.getBlackPlayerNickname().equals(user.getNickname())) {
            throw new MessageException(400, "No access to chat");
        }
        message.setUsername(authentication.getName());

        socket.convertAndSend(String.format("/topic/message/chat/game/%s/players", gameId), message);
    }

    @MessageMapping("/message/chat/game/{gameId}/spectators")
    public void lobbyChatSpectators(Authentication authentication,
                                    @DestinationVariable("gameId") String gameId,
                                    @Payload ChatMessage message) {
        message.setUsername(authentication.getName());

        socket.convertAndSend(String.format("/topic/message/chat/game/%s/spectators", gameId), message);
    }

}
