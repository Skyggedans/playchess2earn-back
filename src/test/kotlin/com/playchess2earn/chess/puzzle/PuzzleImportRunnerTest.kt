package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.backfill.BackfillJournal
import com.playchess2earn.chess.backfill.BackfillMode
import com.playchess2earn.chess.backfill.BackfillProperties
import com.playchess2earn.chess.backfill.BackfillRunStatus
import com.playchess2earn.chess.backfill.Change
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.isNull
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.jdbc.core.JdbcTemplate
import java.nio.file.Path

class PuzzleImportRunnerTest {
    private val jdbcTemplate = mock(JdbcTemplate::class.java)
    private val journal = mock(BackfillJournal::class.java)
    private val properties = PuzzleProperties()
    private val runner = PuzzleImportRunner(jdbcTemplate, PuzzleValidator(), properties, BackfillProperties(), journal)

    private val config = properties.import

    /** A runner pointed at a one-row CSV, in [mode]. */
    private fun importing(
        mode: BackfillMode,
        tempDir: Path,
    ): PuzzleImportRunner {
        val csv = tempDir.resolve("lichess_db_puzzle.csv").toFile()

        csv.writeText("PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes,GameUrl,OpeningTags\n$goodLine\n")

        return PuzzleImportRunner(
            jdbcTemplate,
            PuzzleValidator(),
            PuzzleProperties(import = PuzzleImportProperties(enabled = true, source = csv.path)),
            BackfillProperties(runners = mapOf("puzzleimport" to mode)),
            journal,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** The one change the import journals, after checking the run's mode, status and the rows read. */
    private fun journalled(
        mode: BackfillMode,
        status: BackfillRunStatus,
    ): Change {
        @Suppress("UNCHECKED_CAST")
        val changes = ArgumentCaptor.forClass(List::class.java) as ArgumentCaptor<List<Change>>

        verify(
            journal,
        ).record(eq("puzzleimport"), eq(mode), eq(status), nn(any()), org.mockito.ArgumentMatchers.eq(1), nn(changes.capture()), isNull())

        return changes.value.single()
    }

    /** Mockito's `eq` returns null for the matcher; a Kotlin parameter that is not nullable needs it cast through. */
    private fun <T> eq(value: T): T = nn(org.mockito.ArgumentMatchers.eq(value))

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

    @Test
    fun `a dry run counts what it would insert and inserts nothing`(
        @TempDir tempDir: Path,
    ) {
        given(jdbcTemplate.queryForObject(anyString(), eq(Long::class.java))).willReturn(220L)

        importing(BackfillMode.DRY_RUN, tempDir).run(DefaultApplicationArguments())

        verify(jdbcTemplate, never()).batchUpdate(anyString(), anyList())
        // Offered, not inserted: the INSERT skips ids already in the bank, so a
        // dry run cannot know how many would land — it says how many it would try.
        val change = journalled(BackfillMode.DRY_RUN, BackfillRunStatus.PLANNED)
        assertThat(change.key).isEqualTo("puzzles")
        assertThat(change.before).containsEntry("count", 220L)
        assertThat(
            change.after,
        ).containsEntry("count", 220L).containsEntry("offered", 1).containsEntry("inserted", 0).containsEntry("read", 1)
    }

    @Test
    fun `an apply inserts and journals the count it reached`(
        @TempDir tempDir: Path,
    ) {
        given(jdbcTemplate.queryForObject(anyString(), eq(Long::class.java))).willReturn(220L)
        given(jdbcTemplate.batchUpdate(anyString(), anyList())).willReturn(intArrayOf(1))

        importing(BackfillMode.APPLY, tempDir).run(DefaultApplicationArguments())

        verify(jdbcTemplate).batchUpdate(anyString(), anyList())
        val change = journalled(BackfillMode.APPLY, BackfillRunStatus.APPLIED)
        assertThat(change.key).isEqualTo("puzzles")
        assertThat(change.before).containsEntry("count", 220L)
        assertThat(
            change.after,
        ).containsEntry("count", 221L).containsEntry("offered", 1).containsEntry("inserted", 1).containsEntry("skipped", 0)
    }

    @Test
    fun `a file the bank already holds changes nothing and leaves no row`(
        @TempDir tempDir: Path,
    ) {
        given(jdbcTemplate.queryForObject(anyString(), eq(Long::class.java))).willReturn(220L)
        given(jdbcTemplate.batchUpdate(anyString(), anyList())).willReturn(intArrayOf(0))

        importing(BackfillMode.APPLY, tempDir).run(DefaultApplicationArguments())

        verifyNoInteractions(journal)
    }

    @Test
    fun `switched off, the import does not even read the file`(
        @TempDir tempDir: Path,
    ) {
        importing(BackfillMode.OFF, tempDir).run(DefaultApplicationArguments())

        verifyNoInteractions(jdbcTemplate, journal)
    }
}
