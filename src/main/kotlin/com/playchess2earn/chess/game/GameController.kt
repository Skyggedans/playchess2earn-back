package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.GamePgnRequest
import com.playchess2earn.chess.game.dto.GameHistoryDto
import com.playchess2earn.chess.game.dto.GameRoundDto
import com.playchess2earn.chess.game.dto.HeadToHeadDto
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.text.SimpleDateFormat
import java.util.Date

@RestController
@RequestMapping("/game")
class GameController(
    private val gameService: GameService,
    private val gameHistoryService: GameHistoryService,
    private val headToHeadService: HeadToHeadService,
    private val userService: UserService,
) {
    @GetMapping("/history/{userId}")
    fun getUserHistory(
        @PathVariable userId: Long,
    ): List<GameHistoryDto> = gameHistoryService.history(userId)

    /**
     * Marks a game in the caller's own history (EG-655).
     *
     * PUT rather than POST, and idempotent all the way down: marking a game
     * that is already marked is the same request, which is what a double tap
     * or a second tab sends. The bookmark belongs to whoever is signed in; the
     * path names the game and never the player.
     */
    @PutMapping("/{gameId}/bookmark")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun bookmarkGame(
        authentication: Authentication,
        @PathVariable gameId: String,
    ) {
        val user = userService.getAuthenticatedUser(authentication)

        gameHistoryService.bookmark(userId = user.id!!, gameId = gameId)
    }

    @DeleteMapping("/{gameId}/bookmark")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unbookmarkGame(
        authentication: Authentication,
        @PathVariable gameId: String,
    ) {
        val user = userService.getAuthenticatedUser(authentication)

        gameHistoryService.unbookmark(userId = user.id!!, gameId = gameId)
    }

    /**
     * The caller's own games, as a PGN file.
     *
     * POST for a read, deliberately: the key set is a list of ids too long for
     * a URL, and the endpoint is authenticated, so a bare `<a download>` — which
     * carries no token — was never an option anyway. A GET would also sit
     * behind `@GetMapping("/{gameId}")` in this same controller.
     */
    @PostMapping("/pgn", produces = ["application/x-chess-pgn"])
    fun exportPgn(
        authentication: Authentication,
        @Valid @RequestBody request: GamePgnRequest,
    ): ResponseEntity<String> {
        val user = userService.getAuthenticatedUser(authentication)
        val pgn = gameService.exportPgn(user.id!!, request.gameIds)

        return ResponseEntity
            .ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${attachmentName(user.nickname)}\"")
            .body(pgn)
    }

    /**
     * The download's filename, built from characters a header can carry.
     *
     * A nickname reaches this from the users table, and `Content-Disposition`
     * is a header: a quote closes the parameter early and a newline splits the
     * response. Anything outside the safe set becomes an underscore, and a
     * nickname made entirely of such characters still yields a name.
     */
    private fun attachmentName(nickname: String?): String {
        val stamp = SimpleDateFormat("yyyyMMdd").format(Date())
        val safe =
            nickname
                .orEmpty()
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
                .take(40)
                .trim('_')
                .ifEmpty { "games" }

        return "playchess2earn-$safe-$stamp.pgn"
    }

    @GetMapping("/{gameId}")
    fun getGame(
        @PathVariable gameId: String?,
    ): StompGameDto? = gameId?.let { gameService.getGame(it) }

    @GetMapping("/{gameId}/rounds")
    fun getRounds(
        @PathVariable gameId: String,
    ): List<GameRoundDto> = gameService.getRounds(gameId)

    /**
     * Every board these two players have finished against each other.
     *
     * Public, like the board it is opened from: it says nothing a spectator
     * cannot already read off the two profiles.
     */
    @GetMapping("/{gameId}/h2h")
    fun getHeadToHead(
        @PathVariable gameId: String,
    ): HeadToHeadDto = headToHeadService.forGame(gameId)

    @GetMapping("/{gameId}/rounds/{roundNumber}")
    fun getRound(
        @PathVariable gameId: String,
        @PathVariable roundNumber: Int,
    ): GameRoundDto = gameService.getRound(gameId, roundNumber)

    /**
     * Claims a win by abandonment once the opponent's grace window has run out.
     * Authenticated (it settles money) and idempotent — the scheduled sweep
     * settles the same game within the second, so a claim that arrives second
     * simply finds nothing left to do.
     */
    @PostMapping("/{gameId}/claim-forfeit")
    fun claimForfeit(
        authentication: Authentication,
        @PathVariable gameId: String,
    ) {
        gameService.claimDisconnectForfeit(authentication, gameId)
    }

    @MessageMapping("/game/{gameId}/move")
    fun move(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload gameMoveDto: StompGameMoveDto,
    ) {
        gameService.move(authentication, gameId, gameMoveDto)
    }

    @MessageMapping("/game/{gameId}/interaction")
    fun interaction(
        authentication: Authentication,
        @DestinationVariable("gameId") gameId: String,
        @Payload interactionDto: StompGameInteractionDto,
    ) {
        gameService.processInteraction(authentication, gameId, interactionDto)
    }
}
