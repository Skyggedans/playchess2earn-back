package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.*
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.data.domain.Pageable
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.*
import java.math.BigDecimal


@RestController
@RequestMapping("/lobby")
class LobbyController(
    private val userService: UserService,
    private val lobbyService: LobbyService,
    private val challengeBlockGuard: ChallengeBlockGuard,
) {
    @GetMapping
    fun getGames(
        pageable: Pageable?,
        @RequestParam status: LobbyGameStatus?,
        @RequestParam time: Int?,
        @RequestParam timeIncrement: Int?,
        @RequestParam variant: GameVariant?,
        @RequestParam speed: Speed?,
        @RequestParam bet: BigDecimal?,
        @RequestParam recordable: Boolean?,
        @RequestParam owner: String?
    ): LobbyResponseDto {
        val authentication = SecurityContextHolder.getContext().authentication
        // Endpoint is open to anonymous callers (security config: permitAll);
        // only resolve a real user when the request is actually authenticated.
        val authenticatedUser = authentication
            ?.takeIf { it !is AnonymousAuthenticationToken }
            ?.let { userService.getAuthenticatedUser(it) }

        val filter = LobbyFilterDto(
            status = status,
            time = time,
            timeIncrement = timeIncrement,
            variant = variant,
            speed = speed,
            bet = bet,
            recordable = recordable,
            nickname = owner
        )

        return lobbyService.getGames(authenticatedUser, pageable!!, filter)
    }

    @GetMapping("/{id}")
    fun getGame(@PathVariable id: String): LobbyGameDto = lobbyService.getGame(id)

    @GetMapping("/challenges/incoming")
    fun getIncomingChallenges(authentication: Authentication): List<LobbyGameDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return lobbyService.getIncomingChallenges(user)
    }

    /** The caller's own challenges still waiting for an answer, newest first (EG-800). */
    @GetMapping("/challenges/outgoing")
    fun getOutgoingChallenges(authentication: Authentication): List<LobbyGameDto> =
        lobbyService.getOutgoingChallenges(userService.getAuthenticatedUser(authentication))

    @PostMapping
    fun createGame(
        authentication: Authentication,
        @Valid @RequestBody createDto: LobbyGameCreateDto,
    ): LobbyGameDto {
        val authenticatedUser = userService.getAuthenticatedUser(authentication)

        challengeBlockGuard.requireMayChallenge(authenticatedUser, createDto.nicknameToChallenge)

        return lobbyService.createGame(authenticatedUser, createDto)
    }

    /**
     * [screenCapable] is the joiner's declaration for a Full board: whether
     * their device can share a whole screen (GR-PRES-17, EG-639). Absent from
     * a client that does not declare, which leaves the seat undeclared.
     */
    @PutMapping("/{id}/accept")
    fun acceptGame(
        authentication: Authentication,
        @PathVariable id: String,
        @RequestParam(required = false) screenCapable: Boolean?,
    ): LobbyGameDto {
        val authenticatedUser = userService.getAuthenticatedUser(authentication)

        return lobbyService.acceptGame(authenticatedUser, id, screenCapable)
    }

    @PutMapping("/commission")
    fun setGameCommission(
        authentication: Authentication,
        @Valid @RequestBody priorityDto: LobbyCommissionDto,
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
