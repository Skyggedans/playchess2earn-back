package com.playchess2earn.chess.shared.web

import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.SendTo
import org.springframework.stereotype.Controller
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter


@Controller
class GreetingController {
    @MessageMapping("/connect")
    @SendTo("/topic/notification")
    fun onConnect(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("\"yyyy-MM-dd'T'HH:mm:ss\""))
}