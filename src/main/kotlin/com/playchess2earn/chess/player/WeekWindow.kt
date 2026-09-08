package com.playchess2earn.chess.player

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * The Monday-to-Monday UTC window the catalog's money rail reports on, and the
 * one before it.
 *
 * UTC and Monday for the same reason `GamePerformanceService` picks them: a week
 * that starts wherever the reader happens to be would give two players different
 * totals for the same games.
 */
data class WeekWindow(val start: Instant, val end: Instant) {
    val startDate: Date get() = Date.from(start)
    val endDate: Date get() = Date.from(end)

    /** The window immediately before this one, same length. */
    fun previous(): WeekWindow = WeekWindow(start.minus(java.time.Duration.ofDays(7)), start)

    companion object {
        fun containing(now: Instant): WeekWindow {
            val monday = now.atZone(ZoneOffset.UTC)
                .toLocalDate()
                .with(DayOfWeek.MONDAY)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()

            return WeekWindow(monday, monday.plus(java.time.Duration.ofDays(7)))
        }
    }
}
