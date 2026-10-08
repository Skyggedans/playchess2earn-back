package com.playchess2earn.chess.analysis

import org.springframework.stereotype.Component

/** Re-queues the rounds nobody is analysing any more (EG-529). */
@Component
class GameAnalysisRecoverySchedule(
    private val service: GameAnalysisService,
) {
    fun recover() {
        service.recoverPendingAnalyses()
    }
}
