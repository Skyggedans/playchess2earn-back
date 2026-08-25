package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.maintenance.MaintenancePolicy
import com.playchess2earn.chess.shared.maintenance.PausedGamePort
import com.playchess2earn.chess.shared.maintenance.dto.MaintenancePausedGameDto
import com.playchess2earn.chess.shared.maintenance.dto.MaintenanceStatusDto
import com.playchess2earn.chess.shared.security.UserPrincipal
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant


/**
 * Whether the platform is down for work — the one endpoint that keeps answering
 * while everything else returns 503.
 *
 * Anonymous-friendly by design, like `/geo/status`: the wall is shown to guests
 * too. A signed-in caller additionally gets their own frozen game, so the screen
 * can show the board and the clocks rather than only reassure in the abstract.
 */
@RestController
@RequestMapping("/maintenance")
class MaintenanceController(
    private val maintenancePolicy: MaintenancePolicy,
    private val pausedGamePort: PausedGamePort,
) {
    @GetMapping("/status")
    fun status(): MaintenanceStatusDto {
        val announcement = maintenancePolicy.announcement(Instant.now())

        // Only while the wall is actually up: this endpoint is polled, and a
        // running-games lookup on every poll would be a query per client per
        // interval for an answer nobody is going to draw.
        val pausedGame = announcement.enabled
            .takeIf { it }
            ?.let { currentUserId() }
            ?.let { pausedGamePort.pausedGameOf(it) }

        return MaintenanceStatusDto(
            enabled = announcement.enabled,
            backAt = announcement.backAt?.toString(),
            etaMinutes = announcement.etaMinutes,
            note = announcement.note,
            pausedGame = pausedGame?.let {
                MaintenancePausedGameDto(
                    gameId = it.gameId,
                    opponentNickname = it.opponentNickname,
                    fen = it.fen,
                    moveNumber = it.moveNumber,
                    whiteClockSeconds = it.whiteClockSeconds,
                    blackClockSeconds = it.blackClockSeconds,
                    stakeUsd = it.stakeUsd,
                    viewerSide = it.viewerSide,
                )
            },
        )
    }

    /**
     * The caller's id, or null when the request is anonymous.
     *
     * Read off the principal rather than through `UserService`, which lives in
     * the `user` module — `LobbyController.getGames` resolves an optional caller
     * the same way, minus the module edge this package must not create.
     */
    private fun currentUserId(): Long? =
        (SecurityContextHolder.getContext().authentication)
            ?.takeIf { it !is AnonymousAuthenticationToken }
            ?.principal
            ?.let { it as? UserPrincipal }
            ?.id
}
