package com.playchess2earn.chess.settings

import com.playchess2earn.chess.settings.dto.UserSettingsDto
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*


@RestController
@RequestMapping("/user/@me/settings")
class UserSettingsController(
    private val userSettingsService: UserSettingsService,
) {
    @GetMapping
    fun get(authentication: Authentication): UserSettingsDto =
        userSettingsService.getForCurrentUser(authentication)

    @PutMapping
    fun update(
        authentication: Authentication,
        @RequestBody dto: @Valid UserSettingsDto,
    ): UserSettingsDto = userSettingsService.update(authentication, dto)
}
