package com.playchess2earn.chess.analysis

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Re-queues the rounds nobody is analysing any more (EG-529), on one replica
 * at a time.
 *
 * Its own lock, not a step of [GameAnalysisSweepSchedule]: that sweep is off
 * with the anti-cheat, and a round a player asked for must recover either way.
 * Never at boot: how many rounds are waiting must have nothing to do with
 * whether the app starts. The first pass runs one period after it does.
 */
@Component
class GameAnalysisRecoverySchedule(
    private val service: GameAnalysisService,
) {
    @Scheduled(
        fixedRateString = "\${analysis.recovery.rate:PT1M}",
        initialDelayString = "\${analysis.recovery.rate:PT1M}",
    )
    @SchedulerLock(
        name = "gameAnalysisRecovery",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${analysis.recovery.rate:PT1M}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${analysis.recovery.rate:PT1M}', 'PT5M')}",
    )
    fun recover() {
        try {
            service.recoverPendingAnalyses()
        } catch (e: Exception) {
            log.warn("Game analysis recovery pass failed: {}", e.message)
        }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(GameAnalysisRecoverySchedule::class.java)
    }
}
