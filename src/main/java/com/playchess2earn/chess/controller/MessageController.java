package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.ChatMessage;
import com.playchess2earn.chess.dto.EventMessage;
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

}
