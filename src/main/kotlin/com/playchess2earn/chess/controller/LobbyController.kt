package com.playchess2earn.chess.controller

import com.playchess2earn.chess.dto.*
import com.playchess2earn.chess.enums.LobbyGameStatus
import com.playchess2earn.chess.enums.GameVariant
import com.playchess2earn.chess.service.LobbyService
import com.playchess2earn.chess.service.UserService
import jakarta.validation.Valid
import org.springframework.data.domain.Pageable
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.*
import java.math.BigDecimal

@RestController
@RequestMapping("/lobby")
class LobbyController(
    private val userService: UserService,
    private val lobbyService: LobbyService
) {
    @GetMapping
    fun getGames(
        pageable: Pageable?,
        @RequestParam status: LobbyGameStatus?,
        @RequestParam time: Int?,
        @RequestParam timeIncrement: Int?,
        @RequestParam variant: GameVariant?,
        @RequestParam bet: BigDecimal?,
        @RequestParam recordable: Boolean?,
        @RequestParam owner: String?
    ): LobbyResponseDto {
        val authentication = SecurityContextHolder.getContext().authentication
        val authenticatedUser = userService.getAuthenticatedUser(authentication)

        val filter = LobbyFilterDto(
            status = status,
            time = time,
            timeIncrement = timeIncrement,
            variant = variant,
            bet = bet,
            recordable = recordable,
            nickname = owner
        )

        return lobbyService.getGames(authenticatedUser, pageable!!, filter)
    }

    @GetMapping("/{id}")
    fun getGame(@PathVariable id: String): LobbyGameDto = lobbyService.getGame(id)

    @PostMapping
    fun createGame(authentication: Authentication, @RequestBody createDto: @Valid LobbyGameCreateDto): LobbyGameDto {
        val authenticatedUser = userService.getAuthenticatedUser(authentication)

        return lobbyService.createGame(authenticatedUser, createDto)
    }

    @PutMapping("/{id}/accept")
    fun acceptGame(authentication: Authentication, @PathVariable id: String): LobbyGameDto {
        val authenticatedUser = userService.getAuthenticatedUser(authentication)

        return lobbyService.acceptGame(authenticatedUser, id)
    }

    @PutMapping("/commission")
    fun setGameCommission(
        authentication: Authentication, @RequestBody priorityDto: @Valid LobbyCommissionDto
    ): LobbyGameDto {
        val authenticatedUser = userService.getAuthenticatedUser(authentication)

        return lobbyService.setGameCommission(authenticatedUser, priorityDto)
    }

    @DeleteMapping("/{id}")
    fun cancelGame(authentication: Authentication, @PathVariable id: String) {
        val authenticatedUser = userService.getAuthenticatedUser(authentication)

        lobbyService.cancelGame(authenticatedUser, id)
    }

    @DeleteMapping("/challenge")
    fun cancelAllChallenges(authentication: Authentication) {
        val user = userService.getAuthenticatedUser(authentication)

        lobbyService.cancelAllChallenges(user)
    }
}