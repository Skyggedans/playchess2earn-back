package com.playchess2earn.chess.telegramauth

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.user.dto.TokenDto
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.NotEmpty
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * Sign in from inside the Telegram Mini App (EG-848).
 *
 * One segment under `/auth`, so the single-segment `/auth` permit rule in
 * `WebSecurityConfig` covers it: redeeming the signed `initData` IS the
 * authentication.
 */
@RestController
class TelegramAuthController(
    private val telegramAuthService: TelegramAuthService,
) {
    @PostMapping("/auth/telegram")
    fun signIn(
        @Valid @RequestBody request: TelegramSignInRequestDto,
        servletRequest: HttpServletRequest,
    ): TokenDto = telegramAuthService.signIn(request.initData, servletRequest)
}

data class TelegramSignInRequestDto(
    @param:JsonProperty("initData")
    @field:NotEmpty(message = "required")
    val initData: String,
)
