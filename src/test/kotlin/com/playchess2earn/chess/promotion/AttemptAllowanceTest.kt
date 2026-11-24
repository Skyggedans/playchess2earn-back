package com.playchess2earn.chess.promotion

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AttemptAllowanceTest {
    private fun progress(
        counted: Int,
        required: Int = 50,
        distinct: Int = 10,
        requiredDistinct: Int = 0,
    ) = EligibilityProgress(
        counted = counted,
        required = required,
        distinctOpponents = distinct,
        requiredDistinctOpponents = requiredDistinct,
        excluded = emptyMap(),
    )

    private val rule = AttemptsRule(pawnsOnEligibility = 3, extraPawns = 1, extraEveryGames = 10, dailyCap = 2, campaignCap = 6)

    @Test
    fun `no pawn before eligibility, and the games still to play are counted down`() {
        val allowance = AttemptAllowance.of(rule, progress(counted = 42), used = 0, startedToday = 0)

        assertThat(allowance.earned).isZero()
        assertThat(allowance.canStart).isFalse()
        assertThat(allowance.gamesToNextPawn).isEqualTo(8)
    }

    @Test
    fun `reaching eligibility gives the configured pawns`() {
        val allowance = AttemptAllowance.of(rule, progress(counted = 50), used = 0, startedToday = 0)

        assertThat(allowance.earned).isEqualTo(3)
        assertThat(allowance.available).isEqualTo(3)
        assertThat(allowance.gamesToNextPawn).isEqualTo(10)
    }

    @Test
    fun `every K counted games beyond the requirement give M more`() {
        val allowance = AttemptAllowance.of(rule, progress(counted = 75), used = 1, startedToday = 0)

        assertThat(allowance.earned).isEqualTo(5)
        assertThat(allowance.available).isEqualTo(4)
        assertThat(allowance.gamesToNextPawn).isEqualTo(5)
    }

    @Test
    fun `the campaign cap stops the count and nothing more is promised`() {
        val allowance = AttemptAllowance.of(rule, progress(counted = 500), used = 0, startedToday = 0)

        assertThat(allowance.earned).isEqualTo(6)
        assertThat(allowance.gamesToNextPawn).isNull()
    }

    @Test
    fun `the daily cap stops a start even with pawns left`() {
        val allowance = AttemptAllowance.of(rule, progress(counted = 50), used = 2, startedToday = 2)

        assertThat(allowance.available).isEqualTo(1)
        assertThat(allowance.isDailyCapReached).isTrue()
        assertThat(allowance.canStart).isFalse()
    }

    @Test
    fun `enough games but too few opponents earns nothing yet`() {
        val allowance = AttemptAllowance.of(rule, progress(counted = 60, distinct = 2, requiredDistinct = 5), used = 0, startedToday = 0)

        assertThat(allowance.earned).isZero()
        assertThat(allowance.gamesToNextPawn).isNull()
    }
}
