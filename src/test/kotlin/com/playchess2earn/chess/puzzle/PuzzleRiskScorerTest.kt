package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The puzzle fair-play score (EG-818) against synthetic series.
 *
 * An engine solves puzzles near-perfectly and at a flat pace whatever their
 * difficulty; a human solves about what their rating predicts and slows down
 * as the puzzles get harder. The score must tell those two apart, and must
 * never reach the report threshold on the client's word alone.
 */
class PuzzleRiskScorerTest {
    private val properties = PuzzleProperties()
    private val scorer = PuzzleRiskScorer(properties)
    private val threshold = properties.fairPlay.reportRisk

    /** 1500-rated, solving every 2200–2400 puzzle in about a second a move. */
    private fun engineLike(count: Int = 30): List<PuzzleRiskSample> =
        (0 until count).map { index ->
            PuzzleRiskSample(
                puzzleRating = 2200 + (index % 5) * 50,
                solved = true,
                elapsedMs = 2 * (1100L + (index % 3) * 60),
                solverMoves = 2,
                hintUsed = false,
            )
        }

    /** 1500-rated, solving around half of a 1300–1700 field, slower on the harder ones. */
    private fun humanLike(count: Int = 30): List<PuzzleRiskSample> =
        (0 until count).map { index ->
            val rating = 1300 + (index % 9) * 50

            PuzzleRiskSample(
                puzzleRating = rating,
                solved = index % 2 == 0,
                elapsedMs = 2 * (6_000L + (rating - 1300) * 60L + (index % 4) * 1_500),
                solverMoves = 2,
                hintUsed = index % 7 == 0,
            )
        }

    @Test
    fun `an engine-like series scores above the report threshold and says why`() {
        val score = scorer.score(playerRating = 1500, samples = engineLike())

        assertThat(score.score).isGreaterThanOrEqualTo(threshold)
        assertThat(score.reasons).contains(PuzzleRiskReason.SOLVE_RATE_ABOVE_RATING, PuzzleRiskReason.FAST_FLAT_TIMING)
        assertThat(score.attempts).isEqualTo(30)
    }

    @Test
    fun `a human-like series stays far below it`() {
        val score = scorer.score(playerRating = 1500, samples = humanLike())

        assertThat(score.score).isLessThan(threshold / 2)
        assertThat(score.reasons).doesNotContain(PuzzleRiskReason.SOLVE_RATE_ABOVE_RATING, PuzzleRiskReason.FAST_FLAT_TIMING)
    }

    @Test
    fun `a strong player who is simply underrated is not reported on solve rate alone`() {
        // Solves everything a few hundred points above their rating, at a
        // human pace that grows with difficulty: a sandbagger or a fast
        // improver, a question for the rating system, not for fair play.
        val samples =
            (0 until 30).map { index ->
                val rating = 1700 + (index % 6) * 40

                PuzzleRiskSample(
                    puzzleRating = rating,
                    solved = true,
                    elapsedMs = 2 * (9_000L + (rating - 1700) * 120L),
                    solverMoves = 2,
                    hintUsed = false,
                )
            }

        assertThat(scorer.score(playerRating = 1500, samples = samples).score).isLessThan(threshold)
    }

    @Test
    fun `too short a history is never reportable however it looks`() {
        val score = scorer.score(playerRating = 1500, samples = engineLike(count = properties.fairPlay.minAttempts - 1))

        assertThat(score.score).isLessThan(threshold)
        assertThat(score.reasons).contains(PuzzleRiskReason.INSUFFICIENT_SAMPLE)
    }

    @Test
    fun `telemetry alone never reaches the threshold, not even an automation flag`() {
        val samples =
            humanLike().map {
                it.copy(telemetryMoves = 2, blurCount = 3, hiddenMs = 8_000, unhoveredMoves = 2, webdriver = true, clockDriftMs = 9_000)
            }

        val score = scorer.score(playerRating = 1500, samples = samples)

        assertThat(score.score).isLessThan(threshold)
        assertThat(score.reasons).contains(PuzzleRiskReason.AUTOMATION_FLAG, PuzzleRiskReason.CLOCK_DRIFT)
    }

    @Test
    fun `focus lost before the moves of an engine-like run is named as a reason`() {
        val samples = engineLike().map { it.copy(telemetryMoves = 2, blurCount = 1, hiddenMs = 2_500, unhoveredMoves = 0, webdriver = false) }

        val score = scorer.score(playerRating = 1500, samples = samples)

        assertThat(score.reasons).contains(PuzzleRiskReason.FOCUS_LOSS_BEFORE_MOVES)
        assertThat(score.score).isGreaterThanOrEqualTo(scorer.score(1500, engineLike()).score)
    }

    @Test
    fun `hints pull the score down`() {
        val hinted = engineLike().mapIndexed { index, sample -> sample.copy(hintUsed = index % 2 == 0) }

        assertThat(scorer.score(1500, hinted).score).isLessThan(scorer.score(1500, engineLike()).score)
    }

    @Test
    fun `no attempts at all is a zero, not an error`() {
        val score = scorer.score(playerRating = 1500, samples = emptyList())

        assertThat(score.score).isZero()
        assertThat(score.reasons).containsExactly(PuzzleRiskReason.INSUFFICIENT_SAMPLE)
    }

    @Test
    fun `the score is always inside 0 to 100`() {
        val worst =
            engineLike(60).map {
                it.copy(telemetryMoves = 2, blurCount = 9, hiddenMs = 60_000, unhoveredMoves = 2, webdriver = true, clockDriftMs = 60_000)
            }

        assertThat(scorer.score(800, worst).score).isBetween(0, 100)
    }
}
