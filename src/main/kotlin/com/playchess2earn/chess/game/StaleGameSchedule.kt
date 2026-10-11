package com.playchess2earn.chess.game

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Periodically abandons stale in-progress games and reconciles orphaned LiveKit
 * rooms. ShedLock so it runs once per interval cluster-wide, not once per node.
 */
@Component
class StaleGameSchedule(
    private val cleanupService: StaleGameCleanupService,
    private val props: StaleGameProperties,
) {
    @Scheduled(fixedRateString = "\${game.stale.check-rate:PT1H}")
    @SchedulerLock(
        name = "staleGameCleanup",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${game.stale.check-rate:PT1H}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${game.stale.check-rate:PT1H}', 'PT10M')}",
    )
    fun runScheduledCleanup() {
        if (!props.enabled) return

        // The summary is the admin endpoint's response body; the tick has no one to show it to.
        val _ = cleanupService.cleanup()
    }
}
