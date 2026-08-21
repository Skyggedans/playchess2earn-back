package com.playchess2earn.chess.responsible

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Period boundaries, in UTC, exactly as the screen states them: "counted from
 * midnight, Monday and the 1st (UTC)".
 *
 * UTC and not the player's zone, because the copy promises a single stated
 * reset time ("The cap resets at 00:00 UTC") and a per-player zone would make
 * "today" mean two different windows for the same deposit depending on where
 * the request came from. [dayStart] is the expression
 * `CryptoWithdrawalService.usedTodayUsd` already uses.
 */
object ResponsibleWindows {
    fun start(period: ResponsiblePeriod, now: Instant): Instant = when (period) {
        ResponsiblePeriod.DAY -> now.truncatedTo(ChronoUnit.DAYS)
        ResponsiblePeriod.WEEK ->
            now
                .atZone(ZoneOffset.UTC)
                .with(DayOfWeek.MONDAY)
                .toLocalDate()
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()

        ResponsiblePeriod.MONTH ->
            now
                .atZone(ZoneOffset.UTC)
                .withDayOfMonth(1)
                .toLocalDate()
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
    }

    /** The next boundary — what the client counts down to as "resets at". */
    fun end(period: ResponsiblePeriod, now: Instant): Instant {
        val start = start(period, now)

        return when (period) {
            ResponsiblePeriod.DAY -> start.plus(1, ChronoUnit.DAYS)
            ResponsiblePeriod.WEEK -> start.plus(7, ChronoUnit.DAYS)
            ResponsiblePeriod.MONTH ->
                start
                    .atZone(ZoneOffset.UTC)
                    .plusMonths(1)
                    .toInstant()
        }
    }
}
