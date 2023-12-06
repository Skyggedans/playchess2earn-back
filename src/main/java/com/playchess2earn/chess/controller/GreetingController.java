package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.HelloMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.SendTo;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;

@Slf4j
@Controller
public class GreetingController {

    @MessageMapping("/hello")
    @SendTo("/topic/greetings")
    public HelloMessage greeting(HelloMessage message,
                                 @Header("simpSessionId") String sessionId,
                                 Authentication principal) {
        log.info("Received greeting message {} from {} with sessionId {}", message, principal.getName(), sessionId);
        return new HelloMessage(message.getText());
    }

    @MessageMapping("/hello/preview")
    @SendTo("/topic/preview")
    public HelloMessage preview(HelloMessage message,
                                @Header("simpSessionId") String sessionId,
                                Authentication principal) {
        log.info("Received greeting message {} from {} with sessionId {}", message, principal.getName(), sessionId);
        return new HelloMessage(message.getText());
    }

    @MessageMapping("/connect")
    @SendTo("/topic/notification")
    public String onConnect(String message) {
        return "Connected";
    }

}
