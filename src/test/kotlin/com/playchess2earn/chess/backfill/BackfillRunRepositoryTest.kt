package com.playchess2earn.chess.backfill

import com.playchess2earn.chess.PostgresRepositoryTest
import jakarta.persistence.EntityManager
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

    @Autowired private lateinit var entityManager: EntityManager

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
                Change("puzzles", mapOf("count" to 220L), mapOf("count" to 3_000_000_000L, "roles" to listOf("USER", "SERVICE"))),
            )
        val saved = repository.save(run("seriesscore", Instant.now().truncatedTo(ChronoUnit.MILLIS), changes))

        // Through the column, not the persistence context: without this the
        // read hands back the very object that was saved and proves nothing.
        entityManager.flush()
        entityManager.clear()

        val read = repository.findById(saved.id!!).orElseThrow()

        assertThat(read.changes).hasSize(3)
        assertThat(read.changes[0].key).isEqualTo("g1")
        assertThat(read.changes[0].before).containsEntry("white", 1)
        assertThat(read.changes[0].after).containsEntry("white", 2)
        assertThat(read.changes[1].before).containsEntry("CLASSIC/BLITZ", 1500.0).containsEntry("note", null)
        assertThat(read.changes[1].after).containsEntry("note", "seeded")
        // JSON has no Int/Long: a number comes back as the narrowest type that
        // holds it — 220 as an Int, three billion as a Long. Readers compare
        // values, not boxes.
        assertThat(read.changes[2].before).containsEntry("count", 220)
        assertThat(read.changes[2].after).containsEntry("count", 3_000_000_000L).containsEntry("roles", listOf("USER", "SERVICE"))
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
