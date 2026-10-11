package com.playchess2earn.chess.sponsor

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * The clock behind the watch sampler.
 *
 * **Locked cluster-wide, and that is load-bearing.** Every node running this
 * tick would credit the same viewer once per node — the sampler is idempotent
 * about missions but not about its own counters, so the lock is what makes a
 * minute a minute. `lockAtLeastFor` is set near the tick interval for the same
 * reason `LiveGamesService` sets its own: a second node's offset tick inside
 * the same window must be skipped rather than doubled.
 */
@Component
class MissionWatchSchedule(private val watchService: MissionWatchService) {
    @Scheduled(fixedDelayString = "\${sponsor.watch-tick-ms:60000}")
    @SchedulerLock(
        name = "missionWatchSample",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${sponsor.watch-tick-ms:60000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${sponsor.watch-tick-ms:60000}', 'PT5M')}",
    )
    fun sample() = watchService.sample()
}
