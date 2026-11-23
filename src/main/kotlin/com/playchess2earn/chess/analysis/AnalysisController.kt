package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.CoachQuestionDto
import com.playchess2earn.chess.analysis.dto.GameAnalysisDto
import com.playchess2earn.chess.analysis.dto.GameNarrativeDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter


@RestController
@RequestMapping("/game")
class AnalysisController(
    private val gameAnalysisService: GameAnalysisService,
    private val gameNarrativeService: GameNarrativeService,
    private val coachStreamer: CoachStreamer,
) {
    /**
     * Post-game analysis for a game round (defaults to the current round when
     * `round` is omitted). Returns `status = PENDING` while the deeper engine
     * pass runs (the client polls), `READY` with the full move breakdown +
     * per-player accuracy once done.
     */
    @GetMapping("/{gameId}/analysis")
    fun getAnalysis(
        @PathVariable gameId: String,
        @RequestParam(required = false) round: Int?,
    ): GameAnalysisDto =
        gameAnalysisService.getAnalysis(gameId, round)

    /**
     * AI-written narrative recap of a game round (defaults to the current
     * round). Returns `PENDING` until the engine analysis is `READY`, then
     * `READY` with the recap `text` (written once per round and language and
     * kept), or `FAILED` if generation isn't available. `PENDING` too while
     * another request is writing the same recap. `lang` is a language tag,
     * read as the site language it belongs to; any other reads as English.
     * Open to guests, but since EG-807 the recap itself is served only to a
     * signed-in viewer who unlocked the round: anyone else reads `LOCKED`.
     */
    @GetMapping("/{gameId}/narrative")
    fun getNarrative(
        @PathVariable gameId: String,
        @RequestParam(required = false) round: Int?,
        @RequestParam(required = false) lang: String?,
        authentication: Authentication?,
    ): GameNarrativeDto =
        gameNarrativeService.getNarrative(gameId, round, lang, (authentication?.principal as? UserPrincipal)?.id)

    /**
     * A signed-in player's question to the post-game coach about a finished
     * round (EG-794), answered as Server-Sent Events: `delta` events carrying
     * `{"text"}` to append, then `done` with `{"remainingQuestions"}`, or
     * `error` with `{"error", "message", "remainingQuestions"}` — the round's
     * questions left (EG-807), sent under `remainingFreeQuestions` too. Every
     * refusal before the stream opens is the usual JSON error — see
     * [GameCoachService.open].
     */
    @PostMapping("/{gameId}/coach")
    fun askCoach(
        @PathVariable gameId: String,
        @Valid @RequestBody body: CoachQuestionDto,
        authentication: Authentication,
    ): SseEmitter = coachStreamer.ask(gameId, authentication.userId(), body)

    private fun Authentication.userId(): Long =
        (principal as? UserPrincipal)?.id
            ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Sign in to ask the coach")
}
