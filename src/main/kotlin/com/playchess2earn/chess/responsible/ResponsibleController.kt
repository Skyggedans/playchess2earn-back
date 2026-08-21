package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.responsible.dto.ResponsibleBreakCreateDto
import com.playchess2earn.chess.responsible.dto.ResponsibleLimitUpdateDto
import com.playchess2earn.chess.responsible.dto.ResponsibleRealityCheckDto
import com.playchess2earn.chess.responsible.dto.ResponsibleSessionPulseDto
import com.playchess2earn.chess.responsible.dto.ResponsibleStatusDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The player's own responsible-gaming settings.
 *
 * Under `/user/@me`, so it falls to the authenticated catch-all in
 * `WebSecurityConfig` and needs no entry of its own. Everything here is scoped
 * to the caller — there is no way to read or set anybody else's limits.
 */
@RestController
@RequestMapping("/user/@me/responsible")
class ResponsibleController(
    private val responsibleService: ResponsibleService,
    private val userService: UserService,
) {
    @GetMapping
    fun status(authentication: Authentication): ResponsibleStatusDto =
        responsibleService.status(authentication.userId())

    @PutMapping("/limits")
    fun updateLimit(
        authentication: Authentication,
        @Valid @RequestBody dto: ResponsibleLimitUpdateDto,
    ): ResponsibleStatusDto = responsibleService.updateLimit(authentication.userId(), dto)

    @DeleteMapping("/limits/{field}/pending")
    fun cancelPendingRaise(
        authentication: Authentication,
        @PathVariable field: String,
    ): ResponsibleStatusDto = responsibleService.cancelPendingRaise(authentication.userId(), field)

    @PutMapping("/reality-check")
    fun setRealityCheck(
        authentication: Authentication,
        @Valid @RequestBody dto: ResponsibleRealityCheckDto,
    ): ResponsibleStatusDto = responsibleService.setRealityCheck(authentication.userId(), dto.minutes)

    @PostMapping("/break")
    fun startBreak(
        authentication: Authentication,
        @Valid @RequestBody dto: ResponsibleBreakCreateDto,
    ): ResponsibleStatusDto = responsibleService.startBreak(authentication.userId(), dto)

    @PostMapping("/reopen")
    fun requestReopen(authentication: Authentication): ResponsibleStatusDto =
        responsibleService.requestReopen(authentication.userId())

    @GetMapping("/pulse")
    fun sessionPulse(
        authentication: Authentication,
        @RequestParam since: Long,
    ): ResponsibleSessionPulseDto = responsibleService.sessionPulse(authentication.userId(), since)

    private fun Authentication.userId(): Long =
        userService.getAuthenticatedUser(this).id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
}
