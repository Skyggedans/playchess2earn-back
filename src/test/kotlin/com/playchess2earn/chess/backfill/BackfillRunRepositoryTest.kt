package com.playchess2earn.chess.backfill

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * The journal row against Postgres: the changes go in and come out as the
 * same diff (jsonb), and the two reads the operator makes are indexed.
 */
class BackfillRunRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var repository: BackfillRunRepository

    private fun run(
        runner: String,
        startedAt: Instant,
        changes: List<Change> = emptyList(),
    ) = BackfillRun(
        runner = runner,
        mode = BackfillMode.APPLY,
        status = BackfillRunStatus.APPLIED,
        startedAt = startedAt,
        finishedAt = startedAt.plusSeconds(1),
        examined = 10,
        changed = changes.size,
        changes = changes,
        buildVersion = "0.9.3",
    )

    @Test
    fun `a diff round-trips through the jsonb column`() {
        val changes =
            listOf(
                Change("g1", mapOf("white" to 1, "black" to 0), mapOf("white" to 2, "black" to 0)),
                Change("user:7", mapOf("CLASSIC/BLITZ" to 1500.0, "note" to null), mapOf("CLASSIC/BLITZ" to 1523.4, "note" to "seeded")),
            )
        val saved = repository.save(run("seriesscore", Instant.now().truncatedTo(ChronoUnit.MILLIS), changes))

        val read = repository.findById(saved.id!!).orElseThrow()

        assertThat(read.changes).hasSize(2)
        assertThat(read.changes[0].key).isEqualTo("g1")
        assertThat(read.changes[0].before).containsEntry("white", 1)
        assertThat(read.changes[0].after).containsEntry("white", 2)
        assertThat(read.changes[1].before).containsEntry("CLASSIC/BLITZ", 1500.0).containsEntry("note", null)
        assertThat(read.changes[1].after).containsEntry("note", "seeded")
        assertThat(read.buildVersion).isEqualTo("0.9.3")
    }

    @Test
    fun `the latest runs come newest first, and one repair's history on its own`() {
        val base = Instant.parse("2026-09-21T10:00:00Z")

        repository.save(run("gameduration", base))
        repository.save(run("seriesscore", base.plusSeconds(60)))
        repository.save(run("seriesscore", base.plusSeconds(120)))

        assertThat(
            repository.findTop50ByOrderByStartedAtDesc().map { it.runner },
        ).containsExactly("seriesscore", "seriesscore", "gameduration")
        assertThat(repository.findAllByRunnerOrderByStartedAtDesc("seriesscore").map { it.startedAt })
            .containsExactly(base.plusSeconds(120), base.plusSeconds(60))
    }
}
