package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Re-checks every row of `V45__puzzle_seed.sql` with the *server's* chess engine.
 *
 * The seed was generated and verified with python-chess; this replays it through
 * scalachess, the engine that will actually judge players' moves. Two
 * independent engines agreeing is what makes the seed trustworthy — a FEN or
 * castling edge case where they disagree would otherwise surface as a puzzle
 * nobody can solve, in production, for money.
 */
class PuzzleSeedTest {
    private val validator = PuzzleValidator()

    private val seeded: List<SeedRow> by lazy { parseSeed() }

    @Test
    fun theSeedMigrationIsPresentAndSubstantial() {
        assertThat(seeded).hasSizeGreaterThanOrEqualTo(200)
    }

    @Test
    fun everySeededLineIsLegalAndSolvesToTheEnd() {
        val broken = seeded.filter { !isSolvable(it) }

        assertThat(broken.map { it.lichessId })
            .describedAs("seed rows the server engine cannot replay")
            .isEmpty()
    }

    @Test
    fun everySeededRowDeclaresItsRealPlyCount() {
        val mismatched = seeded.filter { it.solution.size != it.plyCount }

        assertThat(mismatched.map { it.lichessId }).isEmpty()
    }

    @Test
    fun theSeedSpansRatingBandsAndBothColours() {
        assertThat(seeded.minOf { it.rating }).isLessThan(1000)
        assertThat(seeded.maxOf { it.rating }).isGreaterThan(1500)
        // A black-to-move puzzle is what exercises the client's board flip, so
        // the seed alone has to contain some.
        assertThat(seeded.count { it.fen.contains(" b ") }).isGreaterThan(10)
    }

    @Test
    fun noSeededRowLeaksIntoAColumnItDoesNotFit() {
        // The columns are VARCHAR(120)/VARCHAR(255); a silent truncation would
        // corrupt a position rather than fail loudly.
        assertThat(seeded.maxOf { it.fen.length }).isLessThanOrEqualTo(120)
        assertThat(seeded.maxOf { it.solutionUci.length }).isLessThanOrEqualTo(255)
    }

    /** Walks the whole stored line the way a player solving it would. */
    private fun isSolvable(row: SeedRow): Boolean =
        runCatching {
            row.solution.indices.step(2).forEach { ply ->
                val verdict = validator.validate(row.fen, row.solution, ply, row.solution[ply])

                check(verdict is PuzzleMoveVerdict.Correct) { "ply $ply rejected" }
                check(verdict.isSolved == (ply == row.solution.size - 1)) { "ply $ply ended the line early" }
            }
        }.isSuccess

    private data class SeedRow(
        val lichessId: String,
        val fen: String,
        val solutionUci: String,
        val plyCount: Int,
        val rating: Int,
    ) {
        val solution: List<String> get() = solutionUci.split(' ').filter { it.isNotBlank() }
    }

    private fun parseSeed(): List<SeedRow> {
        val sql =
            requireNotNull(javaClass.getResourceAsStream(SEED_RESOURCE)) {
                "$SEED_RESOURCE is missing from the classpath"
            }.bufferedReader().readText()

        return ROW
            .findAll(sql)
            .map { match ->
                val (id, fen, solution, plyCount, rating) = match.destructured

                SeedRow(id, fen, solution, plyCount.toInt(), rating.toInt())
            }.toList()
    }

    companion object {
        private const val SEED_RESOURCE = "/db/migration/V45__puzzle_seed.sql"

        /** ('id', 'fen', 'solution', plyCount, rating, ... */
        private val ROW = Regex("""\('([^']+)',\s*'([^']+)',\s*'([^']+)',\s*(\d+),\s*(\d+),""")
    }
}
