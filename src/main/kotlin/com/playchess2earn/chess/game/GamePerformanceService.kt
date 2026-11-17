package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.GamePerformanceDto
import com.playchess2earn.chess.game.dto.PerformanceBucketDto
import com.playchess2earn.chess.game.dto.PerformancePeriod
import com.playchess2earn.chess.shared.rating.PlayerTitle
import com.playchess2earn.chess.shared.rating.playerTitleLabel
import com.playchess2earn.chess.user.UserService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date

/** Half-open `[start, end)` in epoch millis. */
private data class Window(val start: Instant, val end: Instant)

/**
 * A player's own numbers over a day, a week or a month.
 *
 * One query, not five: a month of one player's rounds is a few hundred rows, and
 * pulling them once lets the streaks, the biggest win and the chart buckets all
 * be read off the same list — where five aggregate queries could disagree with
 * each other about which games were in the window.
 *
 * Windows are UTC calendar boundaries, the convention `V95__games_settled_at`
 * already established for "today's winnings". A viewer-local window would make
 * the same account's "today" differ between two of their own devices.
 */
@Service
class GamePerformanceService(
    private val gamePerformanceRepository: GamePerformanceRepository,
    private val userService: UserService,
) {
    @Transactional(readOnly = true)
    fun performance(
        userId: Long,
        period: PerformancePeriod,
        now: Instant = Instant.now(),
    ): GamePerformanceDto {
        val window = windowFor(period, now)
        val previous = previousWindow(period, window)

        // Both windows in one round trip, split in memory: the previous net is
        // one number, and a second query for it would have to repeat the whole
        // seat-union to get it.
        val rows =
            gamePerformanceRepository.findUserGamesBetween(
                userId = userId,
                finishedStatuses = GameStatus.FINISHED.map { it.name },
                from = Date.from(previous.start),
                to = Date.from(window.end),
            )

        val (earlier, current) = rows.partition { it.playedAt.toInstant() < window.start }

        val net = current.sumOf { it.delta }
        val previousNet = earlier.sumOf { it.delta }
        val rating = userService.findById(userId)?.rating ?: DEFAULT_RATING
        val storedTitle = userService.findById(userId)?.title

        // The ladder is a function of the rating, so both rungs are read off the
        // rating -- a verified title is a badge, and does not move the bar.
        val tier = PlayerTitle.of(rating)
        val nextTitle = PlayerTitle.above(tier)

        return GamePerformanceDto(
            userId = userId,
            period = period,
            windowStart = window.start.toEpochMilli(),
            windowEnd = window.end.toEpochMilli(),
            net = net,
            previousNet = previousNet,
            netPct = netPct(net, previousNet),
            games = current.size,
            wins = current.count { it.won == true },
            losses = current.count { it.won == false },
            // An annulled round is a game played and neither (EG-445).
            draws = current.count { it.won == null && !it.annulled },
            ratingDelta = current.sumOf { it.ratingDelta ?: 0 },
            rating = rating,
            title = playerTitleLabel(storedTitle, rating),
            titleRating = tier?.minRating,
            nextTitle = nextTitle?.name,
            nextTitleRating = nextTitle?.minRating,
            biggestWin = current.map { it.delta }.filter { it > BigDecimal.ZERO }.maxOrNull(),
            currentWinStreak = currentWinStreak(current),
            bestWinStreak = bestWinStreak(current),
            chart = chart(current, window, bucketsFor(period)),
        )
    }

    /**
     * One player's games over `[from, to)`, counted the way [performance]
     * counts them: the weekly digest's figures (EG-765).
     *
     * An annulled round is a game played and no result; a casual round moves
     * no money and, unrated, no rating.
     */
    @Transactional(readOnly = true)
    fun summaryBetween(
        userId: Long,
        from: Instant,
        to: Instant,
    ): GamePeriodSummary {
        val rows =
            gamePerformanceRepository.findUserGamesBetween(
                userId = userId,
                finishedStatuses = GameStatus.FINISHED.map { it.name },
                from = Date.from(from),
                to = Date.from(to),
            )

        return GamePeriodSummary(
            played = rows.size,
            wins = rows.count { it.won == true },
            losses = rows.count { it.won == false },
            draws = rows.count { it.won == null && !it.annulled },
            ratingDelta = rows.sumOf { it.ratingDelta ?: 0 },
            net = rows.sumOf { it.delta },
        )
    }

    /**
     * Percentage change against the previous window, or null when there is
     * nothing to compare against.
     *
     * The denominator is the previous window's magnitude, so a swing from a
     * losing week to a winning one reads as a gain rather than flipping sign
     * with the divisor.
     */
    private fun netPct(
        net: BigDecimal,
        previousNet: BigDecimal,
    ): Int? {
        if (previousNet.compareTo(BigDecimal.ZERO) == 0) {
            return null
        }

        return net
            .subtract(previousNet)
            .divide(previousNet.abs(), 4, RoundingMode.HALF_UP)
            .multiply(BigDecimal(100))
            .setScale(0, RoundingMode.HALF_UP)
            .toInt()
    }

    /** Wins in a row counting back from the newest round; a draw or an annulled round breaks it. */
    private fun currentWinStreak(rows: List<PerformanceGameRow>): Int = rows.reversed().takeWhile { it.won == true }.size

    private fun bestWinStreak(rows: List<PerformanceGameRow>): Int =
        rows
            .fold(0 to 0) { (best, run), row ->
                val next = if (row.won == true) run + 1 else 0

                maxOf(best, next) to next
            }.first

    /**
     * The window cut into [count] equal slices.
     *
     * Equal slices rather than calendar ones so they partition the window with
     * no gap and no overlap whatever its length -- a 31-day month divided into
     * four does not fall on week boundaries, and the chart's labels are drawn
     * from each slice's own start rather than assuming they do.
     */
    private fun chart(
        rows: List<PerformanceGameRow>,
        window: Window,
        count: Int,
    ): List<PerformanceBucketDto> {
        val start = window.start.toEpochMilli()
        val span = window.end.toEpochMilli() - start
        val sums = MutableList(count) { BigDecimal.ZERO }

        for (row in rows) {
            val offset = row.playedAt.time - start
            val index = (offset * count / span).toInt().coerceIn(0, count - 1)

            sums[index] = sums[index].add(row.delta)
        }

        return sums.mapIndexed { index, sum ->
            PerformanceBucketDto(startAt = start + span * index / count, net = sum)
        }
    }

    private fun bucketsFor(period: PerformancePeriod): Int =
        when (period) {
            PerformancePeriod.DAY -> 6
            PerformancePeriod.WEEK -> 7
            PerformancePeriod.MONTH -> 4
        }

    private fun windowFor(
        period: PerformancePeriod,
        now: Instant,
    ): Window {
        val today = LocalDate.ofInstant(now, ZoneOffset.UTC)

        val start =
            when (period) {
                PerformancePeriod.DAY -> today
                PerformancePeriod.WEEK -> today.with(DayOfWeek.MONDAY)
                PerformancePeriod.MONTH -> today.withDayOfMonth(1)
            }

        val end =
            when (period) {
                PerformancePeriod.DAY -> start.plusDays(1)
                PerformancePeriod.WEEK -> start.plusWeeks(1)
                PerformancePeriod.MONTH -> start.plusMonths(1)
            }

        return Window(start.atStartOfDay(ZoneOffset.UTC).toInstant(), end.atStartOfDay(ZoneOffset.UTC).toInstant())
    }

    /** The calendar period immediately before [window] — a month, not 30 days. */
    private fun previousWindow(
        period: PerformancePeriod,
        window: Window,
    ): Window {
        val start = LocalDate.ofInstant(window.start, ZoneOffset.UTC)

        val previousStart =
            when (period) {
                PerformancePeriod.DAY -> start.minusDays(1)
                PerformancePeriod.WEEK -> start.minusWeeks(1)
                PerformancePeriod.MONTH -> start.minusMonths(1)
            }

        return Window(previousStart.atStartOfDay(ZoneOffset.UTC).toInstant(), window.start)
    }

    companion object {
        /** What `User.rating` defaults to, for an account with no games yet. */
        private const val DEFAULT_RATING = 1500
    }
}
