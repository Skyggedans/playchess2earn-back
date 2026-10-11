package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Periodically queues concluded rounds that were never analysed. ShedLock so a
 * batch is claimed once per interval cluster-wide — every node running its own
 * sweep would multiply the load on a shared engine pool by the replica count.
 */
@Component
class GameAnalysisSweepSchedule(
    private val service: GameAnalysisBackfillService,
    private val antiCheat: AntiCheatProperties,
) {
    @Scheduled(fixedRateString = "\${analysis.auto.sweep-rate:PT15M}")
    @SchedulerLock(
        name = "gameAnalysisSweep",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${analysis.auto.sweep-rate:PT15M}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${analysis.auto.sweep-rate:PT15M}', 'PT30M')}",
    )
    fun sweep() {
        // The delegate checks this too, so this line changes no behaviour — it
        // saves a ShedLock round trip every fifteen minutes, and keeps all four
        // anti-cheat schedules the same shape so the next reader does not have
        // to open each one to find out which ones are guarded.
        if (!antiCheat.enabled) return

        service.sweep()
    }
}
