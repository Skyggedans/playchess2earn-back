package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.backfill.BackfillJournal
import com.playchess2earn.chess.backfill.BackfillMode
import com.playchess2earn.chess.backfill.BackfillProperties
import com.playchess2earn.chess.backfill.BackfillRunStatus
import com.playchess2earn.chess.backfill.Change
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.io.File
import java.time.Instant
import java.util.concurrent.ThreadLocalRandom

/**
 * Bulk-loads the Lichess open puzzle database (CC0 1.0) into `puzzles`.
 *
 * Inert unless `puzzle.import.enabled` — the bank is otherwise the seed
 * migration, which is enough for dev, CI and a fresh deploy to never be empty.
 * This is an operator tool, run once against a decompressed
 * `lichess_db_puzzle.csv`.
 *
 * Two things it must get right:
 *
 * 1. **The setup move.** The CSV `FEN` column is the position *before* the
 *    opponent plays `Moves[0]`; the solver's problem starts after it. Storing
 *    the raw column would show the wrong side to move on every single puzzle.
 * 2. **Volume.** A curated few hundred thousand beats all six million: below the
 *    play-count threshold the published ratings are not calibrated, and the tail
 *    buys nothing but a heavier index and seen-set.
 *
 * Idempotent — `ON CONFLICT (lichess_id) DO NOTHING` — so a re-run after a crash
 * resumes rather than duplicating.
 */
@Component
class PuzzleImportRunner(
    private val jdbcTemplate: JdbcTemplate,
    private val validator: PuzzleValidator,
    private val properties: PuzzleProperties,
    private val backfillProperties: BackfillProperties,
    private val journal: BackfillJournal,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        val config = properties.import
        val mode = backfillProperties.modeFor(NAME)

        if (!config.enabled || mode == BackfillMode.OFF) {
            return
        }

        val startedAt = Instant.now()
        val isDryRun = mode == BackfillMode.DRY_RUN

        val source = File(config.source)

        if (!source.isFile) {
            log.error("Puzzle import is enabled but {} is not a readable file", config.source)

            return
        }

        log.info("Importing puzzles from {}{}", source.absolutePath, if (isDryRun) " (dry run: counting, not inserting)" else "")

        val before = jdbcTemplate.queryForObject(COUNT, Long::class.java) ?: 0L
        val counters = Counters()
        val batch = ArrayList<Array<Any?>>(config.batchSize)

        source.bufferedReader().useLines { lines ->
            lines.drop(1).forEach { line ->
                counters.read++

                val row = parse(line, config)

                if (row == null) {
                    counters.skipped++
                } else {
                    batch.add(row)
                }

                if (batch.size >= config.batchSize) {
                    counters.offered += batch.size
                    counters.inserted += flush(batch, isDryRun)
                    log.info("Puzzle import: {} read, {} inserted, {} skipped", counters.read, counters.inserted, counters.skipped)
                }
            }
        }

        counters.offered += batch.size
        counters.inserted += flush(batch, isDryRun)

        log.info(
            "Puzzle import finished: {} read, {} offered to the insert, {} inserted, {} skipped{}",
            counters.read,
            counters.offered,
            counters.inserted,
            counters.skipped,
            if (isDryRun) " (dry run: the insert skips ids already in the bank, so fewer may land)" else "",
        )

        // Nothing offered, nothing changed: no row, like every other repair.
        if (counters.offered == 0 || (!isDryRun && counters.inserted == 0)) return

        journal.record(
            runner = NAME,
            mode = mode,
            status = if (isDryRun) BackfillRunStatus.PLANNED else BackfillRunStatus.APPLIED,
            startedAt = startedAt,
            examined = counters.read.toInt(),
            changes =
                listOf(
                    Change(
                        key = "puzzles",
                        before = mapOf("count" to before),
                        after =
                            mapOf(
                                "count" to before + counters.inserted,
                                "offered" to counters.offered,
                                "inserted" to counters.inserted,
                                "read" to counters.read.toInt(),
                                "skipped" to counters.skipped.toInt(),
                            ),
                    ),
                ),
        )
    }

    /**
     * One CSV line into insert parameters, or null when the row is filtered out
     * or malformed. A malformed row is skipped rather than fatal — one bad line
     * in six million must not abandon the import.
     */
    internal fun parse(
        line: String,
        config: PuzzleImportProperties,
    ): Array<Any?>? =
        runCatching {
            val fields = line.split(',')

            if (fields.size < 9) {
                return null
            }

            val lichessId = fields[0]
            val csvFen = fields[1]
            val moves = fields[2].split(' ').filter { it.isNotBlank() }
            val rating = fields[3].toInt()
            val ratingDev = fields[4].toInt()
            val popularity = fields[5].toInt()
            val nbPlays = fields[6].toInt()
            val themes = fields[7]
            val openingTags = fields.getOrNull(9).orEmpty()

            if (moves.size < 2) {
                return null
            }

            if (nbPlays < config.minNbPlays ||
                popularity < config.minPopularity ||
                ratingDev > config.maxRatingDev ||
                rating < properties.minRating ||
                rating > properties.maxRating
            ) {
                return null
            }

            val setupUci = moves.first()
            val solution = moves.drop(1)
            val fen = validator.advancePastSetup(csvFen, setupUci)

            if (fen.length > FEN_MAX || solution.joinToString(" ").length > SOLUTION_MAX) {
                return null
            }

            arrayOf<Any?>(
                lichessId,
                fen,
                setupUci,
                solution.joinToString(" "),
                solution.size,
                rating,
                ratingDev,
                popularity,
                nbPlays,
                themes.take(THEMES_MAX),
                openingTags.take(OPENING_TAGS_MAX).ifBlank { null },
                ThreadLocalRandom.current().nextDouble(),
            )
        }.getOrNull()

    /**
     * Inserts the batch and returns what Postgres actually wrote — the INSERT
     * skips ids already in the bank. On a dry run nothing is written and nothing
     * counts as inserted; what was offered is counted by the caller.
     */
    private fun flush(
        batch: MutableList<Array<Any?>>,
        isDryRun: Boolean,
    ): Int {
        if (batch.isEmpty()) {
            return 0
        }

        val applied = if (isDryRun) 0 else jdbcTemplate.batchUpdate(INSERT, batch).sum()

        batch.clear()

        return applied
    }

    private class Counters(
        var read: Long = 0,
        var offered: Int = 0,
        var inserted: Int = 0,
        var skipped: Long = 0,
    )

    companion object {
        private val log = LoggerFactory.getLogger(PuzzleImportRunner::class.java)

        private const val FEN_MAX = 120
        private const val SOLUTION_MAX = 255
        private const val THEMES_MAX = 512
        private const val OPENING_TAGS_MAX = 255

        const val NAME = "puzzleimport"

        const val COUNT = "SELECT count(*) FROM puzzles"

        private const val INSERT = """
            INSERT INTO puzzles
                (lichess_id, fen, setup_uci, solution_uci, ply_count, rating, rating_dev,
                 popularity, nb_plays, themes, opening_tags, sort_key, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())
            ON CONFLICT (lichess_id) DO NOTHING
        """
    }
}
