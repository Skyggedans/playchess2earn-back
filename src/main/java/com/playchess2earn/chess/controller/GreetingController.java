package com.playchess2earn.chess.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.SendTo;
import org.springframework.stereotype.Controller;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@Slf4j
@Controller
public class GreetingController {

    @MessageMapping("/connect")
    @SendTo("/topic/notification")
    public String onConnect() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("\"yyyy-MM-dd'T'HH:mm:ss\""));
    }

}
