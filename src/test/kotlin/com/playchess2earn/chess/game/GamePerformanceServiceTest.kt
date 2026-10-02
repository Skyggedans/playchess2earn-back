package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.PerformancePeriod
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The arithmetic on top of the query: which population each figure counts, and
 * what a figure says when it has nothing to say.
 *
 * The repository is faked with a plain list because every one of these is a
 * statement about the aggregation, not about the SQL — that half is pinned in
 * [GamePerformanceRepositoryTest] against a real Postgres.
 */
class GamePerformanceServiceTest {
    private val now: Instant = Instant.parse("2026-08-23T12:00:00Z")

    // 2026-08-23 is a Sunday, so its ISO week opened on Monday the 17th and
    // the previous window is the 10th to the 17th.

    @Test
    fun `net counts this window and previousNet the one before it`() {
        val result =
            performance(
                row(at = "2026-08-16T10:00:00Z", delta = "40"),
                row(at = "2026-08-18T10:00:00Z", delta = "100"),
                row(at = "2026-08-20T10:00:00Z", delta = "-30"),
            )

        assertThat(result.net).isEqualByComparingTo("70")
        assertThat(result.previousNet).isEqualByComparingTo("40")
        assertThat(result.netPct).isEqualTo(75)
    }

    @Test
    fun `netPct is unstated when the previous window netted nothing`() {
        val result = performance(row(at = "2026-08-18T10:00:00Z", delta = "100"))

        // Not zero and not infinity: there is no ratio, and the panel draws a
        // dash rather than inventing one.
        assertThat(result.netPct).isNull()
    }

    @Test
    fun `netPct reads a losing week turning into a winning one as a gain`() {
        val result =
            performance(
                row(at = "2026-08-16T10:00:00Z", delta = "-100"),
                row(at = "2026-08-18T10:00:00Z", delta = "50"),
            )

        assertThat(result.netPct).isEqualTo(150)
    }

    @Test
    fun `games counts casual play, net does not`() {
        val result =
            performance(
                row(at = "2026-08-18T10:00:00Z", delta = "0", won = true),
                row(at = "2026-08-19T10:00:00Z", delta = "60", won = true),
                row(at = "2026-08-20T10:00:00Z", delta = "0", won = null),
            )

        assertThat(result.games).isEqualTo(3)
        assertThat(result.wins).isEqualTo(2)
        assertThat(result.draws).isEqualTo(1)
        assertThat(result.losses).isZero()
        assertThat(result.net).isEqualByComparingTo("60")
    }

    @Test
    fun `the current streak counts back from the newest game and stops at a loss`() {
        val result =
            performance(
                row(at = "2026-08-18T10:00:00Z", won = true),
                row(at = "2026-08-19T10:00:00Z", won = false),
                row(at = "2026-08-20T10:00:00Z", won = true),
                row(at = "2026-08-21T10:00:00Z", won = true),
            )

        assertThat(result.currentWinStreak).isEqualTo(2)
    }

    @Test
    fun `a draw breaks the current streak, because it is not a win`() {
        val result =
            performance(
                row(at = "2026-08-18T10:00:00Z", won = true),
                row(at = "2026-08-19T10:00:00Z", won = true),
                row(at = "2026-08-20T10:00:00Z", won = null),
            )

        assertThat(result.currentWinStreak).isZero()
        assertThat(result.bestWinStreak).isEqualTo(2)
    }

    @Test
    fun `an annulled round is a game played, neither a draw nor a win`() {
        // EG-445: the verdict made it nobody's result, so it breaks the run too.
        val result =
            performance(
                row(at = "2026-08-18T10:00:00Z", won = true),
                row(at = "2026-08-19T10:00:00Z", won = null, annulled = true),
            )

        assertThat(result.games).isEqualTo(2)
        assertThat(result.wins).isEqualTo(1)
        assertThat(result.draws).isZero()
        assertThat(result.losses).isZero()
        assertThat(result.currentWinStreak).isZero()
    }

    @Test
    fun `the best streak finds a run in the middle of the window`() {
        val result =
            performance(
                row(at = "2026-08-17T10:00:00Z", won = false),
                row(at = "2026-08-18T10:00:00Z", won = true),
                row(at = "2026-08-19T10:00:00Z", won = true),
                row(at = "2026-08-20T10:00:00Z", won = true),
                row(at = "2026-08-21T10:00:00Z", won = false),
                row(at = "2026-08-22T10:00:00Z", won = true),
            )

        assertThat(result.bestWinStreak).isEqualTo(3)
        assertThat(result.currentWinStreak).isEqualTo(1)
    }

    @Test
    fun `the biggest win is unstated when nothing was won`() {
        val result =
            performance(
                row(at = "2026-08-18T10:00:00Z", delta = "-40", won = false),
                row(at = "2026-08-19T10:00:00Z", delta = "0", won = null),
            )

        assertThat(result.biggestWin).isNull()
    }

    @Test
    fun `the biggest win is the largest single game, not the total`() {
        val result =
            performance(
                row(at = "2026-08-18T10:00:00Z", delta = "40", won = true),
                row(at = "2026-08-19T10:00:00Z", delta = "95", won = true),
                row(at = "2026-08-20T10:00:00Z", delta = "25", won = true),
            )

        assertThat(result.biggestWin).isEqualByComparingTo("95")
    }

    @Test
    fun `the rating delta is summed over the window only`() {
        val result =
            performance(
                row(at = "2026-08-16T10:00:00Z", ratingDelta = 100),
                row(at = "2026-08-18T10:00:00Z", ratingDelta = 11),
                row(at = "2026-08-19T10:00:00Z", ratingDelta = -4),
            )

        assertThat(result.ratingDelta).isEqualTo(7)
    }

    @Test
    fun `a week is seven buckets that partition it with no gap`() {
        val result = performance(row(at = "2026-08-18T10:00:00Z", delta = "30"))

        assertThat(result.chart).hasSize(7)
        assertThat(result.chart.first().startAt).isEqualTo(result.windowStart)

        val step = (result.windowEnd - result.windowStart) / 7

        assertThat(result.chart.map { it.startAt })
            .isEqualTo(List(7) { result.windowStart + step * it })

        // 2026-08-18 is the second day of that week.
        assertThat(result.chart[1].net).isEqualByComparingTo("30")
        assertThat(result.chart[0].net).isEqualByComparingTo("0")
    }

    @Test
    fun `a day is six buckets and a month is four`() {
        assertThat(performance(period = PerformancePeriod.DAY).chart).hasSize(6)
        assertThat(performance(period = PerformancePeriod.MONTH).chart).hasSize(4)
    }

    @Test
    fun `a day window is the UTC calendar day, not the last 24 hours`() {
        val result = performance(period = PerformancePeriod.DAY)

        assertThat(result.windowStart).isEqualTo(Instant.parse("2026-08-23T00:00:00Z").toEpochMilli())
        assertThat(result.windowEnd).isEqualTo(Instant.parse("2026-08-24T00:00:00Z").toEpochMilli())
    }

    @Test
    fun `the next rung up is the one the rating has not reached`() {
        val result = performance(rating = 1263)

        assertThat(result.title).isNull()
        assertThat(result.titleRating).isNull()
        assertThat(result.nextTitle).isEqualTo("CM")
        assertThat(result.nextTitleRating).isEqualTo(1900)
    }

    @Test
    fun `a rung's floor comes back so a bar can be drawn across the band`() {
        val result = performance(rating = 2150)

        assertThat(result.title).isEqualTo("FM")
        assertThat(result.titleRating).isEqualTo(2100)
        assertThat(result.nextTitle).isEqualTo("IM")
        assertThat(result.nextTitleRating).isEqualTo(2300)
    }

    @Test
    fun `there is nothing above the top of the ladder`() {
        val result = performance(rating = 2600)

        assertThat(result.title).isEqualTo("GM")
        assertThat(result.nextTitle).isNull()
        assertThat(result.nextTitleRating).isNull()
    }

    @Test
    fun `a verified title survives a rating that would not earn it`() {
        val result = performance(rating = 1263, storedTitle = "GM")

        assertThat(result.title).isEqualTo("GM")
        // The bar still tracks the rating: a badge does not move it.
        assertThat(result.titleRating).isNull()
        assertThat(result.nextTitle).isEqualTo("CM")
    }

    // ---------------------------------------------------------------- fixtures

    private fun performance(
        vararg rows: PerformanceGameRow,
        period: PerformancePeriod = PerformancePeriod.WEEK,
        rating: Int = 1500,
        storedTitle: String? = null,
    ) = service(rows.toList(), rating, storedTitle).performance(USER_ID, period, now)

    private fun service(
        rows: List<PerformanceGameRow>,
        rating: Int,
        storedTitle: String?,
    ): GamePerformanceService {
        val repository = mock(GamePerformanceRepository::class.java)
        val users = mock(UserService::class.java)

        given(
            repository.findUserGamesBetween(
                anyLong(),
                nn(anyList()),
                nn(any(Date::class.java)),
                nn(any(Date::class.java)),
            ),
        ).willReturn(rows)
        given(users.findById(USER_ID)).willReturn(user(rating, storedTitle))

        return GamePerformanceService(repository, users)
    }

    private fun user(
        rating: Int,
        storedTitle: String?,
    ) = User(
        id = USER_ID,
        email = "zoe@example.com",
        nickname = "zugzwang_zoe",
        roles = listOf(UserRole.USER),
        rating = rating,
        title = storedTitle,
    )

    private fun row(
        at: String,
        delta: String = "0",
        won: Boolean? = true,
        ratingDelta: Int? = null,
        annulled: Boolean = false,
    ) = object : PerformanceGameRow {
        override val playedAt: Date = Date.from(Instant.parse(at))
        override val won: Boolean? = won
        override val annulled: Boolean = annulled
        override val delta: BigDecimal = BigDecimal(delta)
        override val ratingDelta: Int? = ratingDelta
    }

    /** Mockito's matchers return null, which Kotlin's non-null params reject. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val USER_ID = 42L
    }
}
