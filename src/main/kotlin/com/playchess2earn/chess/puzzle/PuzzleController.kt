package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.puzzle.dto.PuzzleDemoDto
import com.playchess2earn.chess.puzzle.dto.PuzzleHintDto
import com.playchess2earn.chess.puzzle.dto.PuzzleHintResultDto
import com.playchess2earn.chess.puzzle.dto.PuzzleHubDto
import com.playchess2earn.chess.puzzle.dto.PuzzleLeaderboardDto
import com.playchess2earn.chess.puzzle.dto.PuzzleModeDto
import com.playchess2earn.chess.puzzle.dto.PuzzleMoveDto
import com.playchess2earn.chess.puzzle.dto.PuzzleMoveResultDto
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionCreateDto
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionDto
import com.playchess2earn.chess.puzzle.dto.PuzzleStatsDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The puzzles HTTP surface.
 *
 * Solver actions are REST rather than STOMP on purpose: a move needs a
 * synchronous, ordered, idempotent request/response that hands back the next
 * puzzle. STOMP's fire-and-forget would make retries and duplicate suppression
 * harder for nothing, because what has to fan out here is the scoreboard, not
 * the move — unlike `game`, where the opponent must see it.
 *
 * Authorization lives in `WebSecurityConfig`, which authenticates anything not
 * explicitly permitted; only `/puzzles/modes` and `/puzzles/leaderboard` are
 * public, so the landing page can show the modes to a guest.
 */
@RestController
@RequestMapping("/puzzles")
class PuzzleController(
    private val puzzleService: PuzzleService,
    private val puzzleQueryService: PuzzleQueryService,
    private val userService: UserService,
) {
    @GetMapping("/modes")
    fun modes(): List<PuzzleModeDto> = puzzleQueryService.getModes()

    @GetMapping("/leaderboard")
    fun leaderboard(authentication: Authentication?): PuzzleLeaderboardDto = puzzleQueryService.getLeaderboard(viewerId(authentication))

    /**
     * One easy puzzle *with* its solution, for the landing page.
     *
     * Public and deliberately separate from the serve path: nothing here is
     * rated, scored or paid, so handing over the answer costs nothing — and the
     * paid path keeps its rule that a solution never leaves the server.
     */
    @GetMapping("/demo")
    fun demo(): PuzzleDemoDto =
        puzzleQueryService.getDemoPuzzle()
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No demo puzzle available")

    @GetMapping("/hub")
    fun hub(authentication: Authentication): PuzzleHubDto = puzzleQueryService.getHub(userService.getAuthenticatedUser(authentication))

    @GetMapping("/stats/@me")
    fun stats(authentication: Authentication): PuzzleStatsDto =
        puzzleQueryService.getStats(userService.getAuthenticatedUser(authentication))

    @PostMapping("/sessions")
    fun startSession(
        authentication: Authentication,
        @Valid @RequestBody dto: PuzzleSessionCreateDto,
    ): PuzzleSessionDto = puzzleService.startSession(userService.getAuthenticatedUser(authentication), dto)

    @PostMapping("/sessions/{sessionId}/cashout")
    fun cashOut(
        authentication: Authentication,
        @PathVariable sessionId: String,
    ): PuzzleSessionDto = puzzleService.cashOut(userService.getAuthenticatedUser(authentication), sessionId)

    /**
     * Finish early: ends the caller's run in a tournament while the field plays
     * on. Idempotent, so a double tap or a retry after a lost response is safe.
     */
    @PostMapping("/sessions/{sessionId}/finish")
    fun finish(
        authentication: Authentication,
        @PathVariable sessionId: String,
    ): PuzzleSessionDto = puzzleService.finish(userService.getAuthenticatedUser(authentication), sessionId)

    @PostMapping("/free")
    fun startFree(authentication: Authentication): PuzzleSessionDto =
        puzzleService.startFree(userService.getAuthenticatedUser(authentication))

    @GetMapping("/sessions/{sessionId}")
    fun session(
        authentication: Authentication,
        @PathVariable sessionId: String,
    ): PuzzleSessionDto = puzzleQueryService.getSession(userService.getAuthenticatedUser(authentication), sessionId)

    @PostMapping("/sessions/{sessionId}/move")
    fun move(
        authentication: Authentication,
        @PathVariable sessionId: String,
        @Valid @RequestBody dto: PuzzleMoveDto,
    ): PuzzleMoveResultDto = puzzleService.move(userService.getAuthenticatedUser(authentication), sessionId, dto)

    @PostMapping("/sessions/{sessionId}/hint")
    fun hint(
        authentication: Authentication,
        @PathVariable sessionId: String,
        @Valid @RequestBody dto: PuzzleHintDto,
    ): PuzzleHintResultDto = puzzleService.hint(userService.getAuthenticatedUser(authentication), sessionId, dto.ordinal)

    @DeleteMapping("/sessions/{sessionId}")
    fun leave(
        authentication: Authentication,
        @PathVariable sessionId: String,
    ): PuzzleSessionDto = puzzleService.leave(userService.getAuthenticatedUser(authentication), sessionId)

    /** The leaderboard is public, so an anonymous caller simply has no own row. */
    private fun viewerId(authentication: Authentication?): Long? = (authentication?.principal as? UserPrincipal)?.id
}
