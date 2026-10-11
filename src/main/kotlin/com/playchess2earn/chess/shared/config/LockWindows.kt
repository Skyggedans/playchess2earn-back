package com.playchess2earn.chess.shared.config

import org.springframework.format.annotation.DurationFormat
import org.springframework.format.datetime.standard.DurationFormatterUtils
import java.time.Duration

/**
 * How long a job that runs once a period across the cluster holds its
 * ShedLock (EG-530), worked out from the job's own period, so a `.env` that
 * changes the period moves the window with it.
 *
 * ShedLock alone only keeps two replicas from running a job at the same
 * moment. The replicas tick out of phase, each from its own boot, and a lock
 * let go when the run ends is free again by the other replica's tick: the job
 * ran twice a period. Held from the start of a run for [atLeast], the period
 * less a margin, the lock is still taken when the other replica's tick comes,
 * and free again just before the holder's own next tick.
 *
 * Called from the annotation as the bean `lockWindows`, with the period
 * written the way `@Scheduled` writes it:
 *
 * ```
 * @Scheduled(fixedRateString = "\${game.stale.check-rate:PT1H}")
 * @SchedulerLock(
 *     name = "staleGameCleanup",
 *     lockAtLeastFor = "#{@lockWindows.atLeast('\${game.stale.check-rate:PT1H}')}",
 *     lockAtMostFor = "#{@lockWindows.atMost('\${game.stale.check-rate:PT1H}', 'PT10M')}",
 * )
 * ```
 *
 * The price is paid when the holder is gone. The lock outlives a replica that
 * dies, and a deploy that restarts both (it is a Redis key), so the next run
 * waits for the window to lapse and then for a tick: close to two periods at
 * worst, twelve hours for the six-hourly sweeps.
 *
 * `ScheduledJobLockWindowTest` holds every locked job to this.
 */
class LockWindows {
    /**
     * `lockAtLeastFor` of a job run every [period]: the period less a tenth
     * of it or less a minute, whichever leaves more. The window counts from
     * when the run took the lock, so a run that started a little late still
     * lets the holder's next tick find the lock free; the margin is that
     * "a little". For a `fixedDelay` job it means runs start at least the
     * window apart across the cluster, not a delay after the last one ended.
     */
    fun atLeast(period: Any): Duration {
        val every = durationOf(period)

        return every - minOf(every.dividedBy(10), MARGIN)
    }

    /**
     * `lockAtMostFor`: [floor], the longest the job's run is allowed, or the
     * whole period when that is longer. ShedLock refuses a lock whose ceiling
     * is under its window at every run, and the job then never runs at all.
     */
    fun atMost(
        period: Any,
        floor: String,
    ): Duration = maxOf(durationOf(period), durationOf(floor))

    /** A period as `@Scheduled` reads it: a string in its own formats, milliseconds when a bare number. */
    private fun durationOf(period: Any): Duration =
        when (period) {
            is Duration -> period
            is Number -> Duration.ofMillis(period.toLong())
            else -> DurationFormatterUtils.detectAndParse(period.toString(), DurationFormat.Unit.MILLIS)
        }

    private companion object {
        val MARGIN: Duration = Duration.ofMinutes(1)
    }
}
