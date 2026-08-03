package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.jdbc.core.JdbcTemplate

class PuzzleImportRunnerTest {
    private val jdbcTemplate = mock(JdbcTemplate::class.java)
    private val properties = PuzzleProperties()
    private val runner = PuzzleImportRunner(jdbcTemplate, PuzzleValidator(), properties)

    private val config = properties.import

    /**
     * A real row: the CSV FEN is black to move, `f2g3` is the opponent's setup
     * move, and the solver's problem starts after it.
     */
    private val goodLine =
        "abcd1,6k1/5ppp/8/8/8/8/5PPP/R5K1 b - - 0 1,f7f6 a1a8,1200,80,95,900,backRank mate,https://lichess.org/x,"

    @Test
    fun storesThePositionAdvancedPastTheSetupMoveNotTheRawCsvColumn() {
        val row = requireNotNull(runner.parse(goodLine, config))

        // The stored FEN must be white to move: the solver plays next, not the
        // opponent whose setup move the CSV column precedes.
        assertThat(row[1] as String).contains(" w ")
        assertThat(row[1] as String).startsWith("6k1/6pp/5p2")
        assertThat(row[2]).isEqualTo("f7f6")
    }

    @Test
    fun storesOnlyTheSolverLineAsTheSolution() {
        val row = requireNotNull(runner.parse(goodLine, config))

        assertThat(row[3]).isEqualTo("a1a8")
        assertThat(row[4]).isEqualTo(1)
    }

    @Test
    fun dropsRowsBelowThePlayCountThreshold() {
        val unplayed = goodLine.replace(",900,", ",12,")

        assertThat(runner.parse(unplayed, config)).isNull()
    }

    @Test
    fun dropsRowsBelowThePopularityThreshold() {
        val unpopular = goodLine.replace(",95,", ",10,")

        assertThat(runner.parse(unpopular, config)).isNull()
    }

    @Test
    fun dropsRowsWhoseRatingIsTooLooselyEstimated() {
        val noisy = goodLine.replace(",1200,80,", ",1200,400,")

        assertThat(runner.parse(noisy, config)).isNull()
    }

    @Test
    fun dropsRowsOutsideTheBanksRatingBounds() {
        val tooHard = goodLine.replace(",1200,80,", ",2900,80,")

        assertThat(runner.parse(tooHard, config)).isNull()
    }

    @Test
    fun skipsAMalformedRowRatherThanFailingTheWholeImport() {
        // One bad line in six million must not abandon the run.
        assertThat(runner.parse("not,a,puzzle", config)).isNull()
        assertThat(runner.parse("", config)).isNull()
        assertThat(runner.parse("id,not-a-fen,e2e4 e7e5,1200,80,95,900,theme,url,", config)).isNull()
    }

    @Test
    fun skipsARowWithNoSolverMoveAfterTheSetupMove() {
        val setupOnly = goodLine.replace(",f7f6 a1a8,", ",f7f6,")

        assertThat(runner.parse(setupOnly, config)).isNull()
    }

    @Test
    fun givesEveryRowASortKeyInsideTheSeekRange() {
        val key = requireNotNull(runner.parse(goodLine, config))[11] as Double

        assertThat(key).isBetween(0.0, 1.0)
    }
}
