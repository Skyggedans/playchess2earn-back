package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.GameAnalysisDto
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController


@RestController
@RequestMapping("/game")
class AnalysisController(
    private val gameAnalysisService: GameAnalysisService,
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
}
