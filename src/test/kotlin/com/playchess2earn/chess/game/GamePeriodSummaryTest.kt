package com.playchess2earn.chess.game

import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The weekly digest's game figures (EG-765): one player's rounds over an
 * arbitrary `[from, to)`, folded the way the performance panel folds them.
 */
class GamePeriodSummaryTest {
    private val from: Instant = Instant.parse("2026-11-09T00:00:00Z")
    private val to: Instant = Instant.parse("2026-11-16T00:00:00Z")

    @Test
    fun `the summary counts every round played and each result once`() {
        val summary =
            summary(
                row(won = true, delta = "9.50", ratingDelta = 8),
                row(won = true, delta = "4.75", ratingDelta = 6),
                row(won = false, delta = "-5", ratingDelta = -7),
                row(won = null, delta = "0", ratingDelta = 1),
            )

        assertThat(summary.played).isEqualTo(4)
        assertThat(summary.wins).isEqualTo(2)
        assertThat(summary.losses).isEqualTo(1)
        assertThat(summary.draws).isEqualTo(1)
        assertThat(summary.ratingDelta).isEqualTo(8)
        assertThat(summary.net).isEqualByComparingTo("9.25")
    }

    @Test
    fun `an annulled round is a game played and no result`() {
        val summary = summary(row(won = null, annulled = true))

        assertThat(summary.played).isEqualTo(1)
        assertThat(summary.draws).isZero()
        assertThat(summary.wins).isZero()
        assertThat(summary.losses).isZero()
    }

    @Test
    fun `a casual round moves no rating and reads as zero`() {
        val summary = summary(row(won = true, ratingDelta = null))

        assertThat(summary.ratingDelta).isZero()
        assertThat(summary.net).isEqualByComparingTo("0")
    }

    @Test
    fun `a week without a round is empty`() {
        assertThat(summary().played).isZero()
        assertThat(summary().isEmpty).isTrue()
    }

    @Test
    fun `the window asked for is the window queried`() {
        val repository = repositoryReturning(emptyList())

        GamePerformanceService(repository, mock(UserService::class.java)).summaryBetween(USER_ID, from, to)

        org.mockito.Mockito
            .verify(repository)
            .findUserGamesBetween(
                eq(USER_ID),
                nn(eq(GameStatus.FINISHED.map { it.name })),
                nn(eq(Date.from(from))),
                nn(eq(Date.from(to))),
            )
    }

    // ---------------------------------------------------------------- fixtures

    private fun summary(vararg rows: PerformanceGameRow): GamePeriodSummary =
        GamePerformanceService(repositoryReturning(rows.toList()), mock(UserService::class.java))
            .summaryBetween(USER_ID, from, to)

    private fun repositoryReturning(rows: List<PerformanceGameRow>): GamePerformanceRepository {
        val repository = mock(GamePerformanceRepository::class.java)

        given(
            repository.findUserGamesBetween(
                anyLong(),
                nn(anyList()),
                nn(any(Date::class.java)),
                nn(any(Date::class.java)),
            ),
        ).willReturn(rows)

        return repository
    }

    private fun row(
        won: Boolean?,
        delta: String = "0",
        ratingDelta: Int? = null,
        annulled: Boolean = false,
    ) = object : PerformanceGameRow {
        override val playedAt: Date = Date.from(Instant.parse("2026-11-11T12:00:00Z"))
        override val won: Boolean? = won
        override val annulled: Boolean = annulled
        override val delta: BigDecimal = BigDecimal(delta)
        override val ratingDelta: Int? = ratingDelta
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val USER_ID = 7L
    }
}
