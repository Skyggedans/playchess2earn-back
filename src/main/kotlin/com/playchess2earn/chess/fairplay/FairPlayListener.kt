package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.shared.event.GameAnalysisReadyEvent
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component

/**
 * Scores a round as soon as its analysis is ready.
 *
 * Durable (`@ApplicationModuleListener`) so a restart between the analysis
 * committing and the scoring running does not silently leave a game unexamined —
 * and unexamined games are the whole hole this feature exists to close. The
 * sweep is the second line for anything that still slips through.
 */
@Component
class FairPlayListener(
    private val scoringService: FairPlayScoringService,
) {
    private val log = LoggerFactory.getLogger(FairPlayListener::class.java)

    @ApplicationModuleListener
    fun onAnalysisReady(event: GameAnalysisReadyEvent) {
        try {
            scoringService.score(event.gameId, event.roundNumber)
        } catch (e: Exception) {
            // Fail soft: a scoring bug must never be able to break the analysis
            // pipeline that feeds the product's own analysis screen.
            log.warn(
                "Fair-play scoring failed for game {} round {}: {}",
                event.gameId,
                event.roundNumber,
                e.message,
            )
        }
    }
}
