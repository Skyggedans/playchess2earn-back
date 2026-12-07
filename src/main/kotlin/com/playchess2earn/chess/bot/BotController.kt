package com.playchess2earn.chess.bot

import com.playchess2earn.chess.bot.dto.BotGameCreatedDto
import com.playchess2earn.chess.bot.dto.BotGameRequestDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** A game against a bot (EG-882), for a signed-in player; see [BotGameService]. */
@RestController
@RequestMapping("/bot-games")
class BotController(
    private val userService: UserService,
    private val botGameService: BotGameService,
) {
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun start(
        authentication: Authentication,
        @Valid @RequestBody request: BotGameRequestDto,
    ): BotGameCreatedDto = botGameService.start(userService.getAuthenticatedUser(authentication), request)
}
