package com.playchess2earn.chess.tournament

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The arena scoring rule.
 *
 * The lobby FAQ states it to players, worked example and all, so these tests
 * are that copy turned into assertions. A boundary off by one game here pays
 * the wrong player at the end of a close arena.
 */
class TournamentScoringTest {
    @Test
    fun aWinIsTwoADrawIsOneAndALossIsNothing() {
        assertThat(cold(WIN).points).isEqualTo(2)
        assertThat(cold(DRAW).points).isEqualTo(1)
        assertThat(cold(LOSS).points).isEqualTo(0)
    }

    @Test
    fun twoWinsFollowedByADrawIsSixPoints() {
        // The FAQ's own worked example, verbatim: 2 + 2 + (2 × 1). The streak
        // starts AFTER the second win, so the second win itself still pays 2.
        var streak = 0
        var onFire = false
        var total = 0

        listOf(WIN, WIN, DRAW).forEach { score ->
            val award = TournamentScoring.award(score, streak, onFire)

            total += award.points
            streak = award.streakWins
            onFire = award.onFire
        }

        assertThat(total).isEqualTo(6)
    }

    @Test
    fun theSecondConsecutiveWinLightsTheStreakButStillScoresSingle() {
        val first = TournamentScoring.award(WIN, streakWins = 0, onFire = false)
        val second = TournamentScoring.award(WIN, first.streakWins, first.onFire)

        assertThat(first.points).isEqualTo(2)
        assertThat(first.onFire).isFalse()
        assertThat(second.points).isEqualTo(2)
        assertThat(second.onFire).isTrue()
    }

    @Test
    fun aThirdWinOnAStreakPaysDouble() {
        assertThat(hot(WIN).points).isEqualTo(4)
    }

    @Test
    fun aDrawOnAStreakPaysDoubleButBreaksIt() {
        val award = hot(DRAW)

        assertThat(award.points).isEqualTo(2)
        assertThat(award.onFire).isFalse()
        assertThat(award.streakWins).isEqualTo(0)
    }

    @Test
    fun aLossOnAStreakPaysNothingAndBreaksIt() {
        // Doubling zero is still zero — the multiplier cannot rescue a loss.
        val award = hot(LOSS)

        assertThat(award.points).isEqualTo(0)
        assertThat(award.onFire).isFalse()
    }

    @Test
    fun aStreakCanBeReLitAfterItBreaks() {
        var streak = 0
        var onFire = false

        listOf(WIN, WIN, LOSS, WIN, WIN).forEach { score ->
            val award = TournamentScoring.award(score, streak, onFire)

            streak = award.streakWins
            onFire = award.onFire
        }

        assertThat(onFire).isTrue()
    }

    @Test
    fun theAwardReportsWhetherTheMultiplierAppliedToThisGameNotTheNext() {
        // The standings replay the chip that was actually paid, so the flag has
        // to describe the game just played rather than the state after it.
        val second = TournamentScoring.award(WIN, streakWins = 1, onFire = false)

        assertThat(second.wasOnFire).isFalse()
        assertThat(second.onFire).isTrue()
    }

    @Test
    fun beatingAStrongerFieldCountsForMoreThanBeatingAWeakOne() {
        val overStrong = TournamentScoring.performanceDelta(2400, WIN)
        val overWeak = TournamentScoring.performanceDelta(1200, WIN)

        assertThat(overStrong).isGreaterThan(overWeak)
    }

    @Test
    fun losingToAStrongPlayerCostsLessThanLosingToAWeakOne() {
        val toStrong = TournamentScoring.performanceDelta(2400, LOSS)
        val toWeak = TournamentScoring.performanceDelta(1200, LOSS)

        assertThat(toStrong).isGreaterThan(toWeak)
    }

    @Test
    fun aDrawContributesTheOpponentsOwnRating() {
        assertThat(TournamentScoring.performanceDelta(1500, DRAW)).isEqualTo(1500L)
    }

    private fun cold(score: Double) = TournamentScoring.award(score, streakWins = 0, onFire = false)

    private fun hot(score: Double) = TournamentScoring.award(score, streakWins = 2, onFire = true)

    private companion object {
        const val WIN = 1.0
        const val DRAW = 0.5
        const val LOSS = 0.0
    }
}
