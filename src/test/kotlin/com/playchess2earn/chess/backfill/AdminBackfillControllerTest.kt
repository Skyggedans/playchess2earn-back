package com.playchess2earn.chess.backfill

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionStatus
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.Optional

/**
 * The operator's reads: the latest runs come without their changes, one run
 * comes whole, and a dry run on demand is a plan — nothing written to the
 * rows and nothing to the journal.
 */
class AdminBackfillControllerTest {
    private val repository = mock(BackfillRunRepository::class.java)
    private val transactionManager =
        mock(PlatformTransactionManager::class.java).also {
            given(it.getTransaction(any())).willReturn(mock(TransactionStatus::class.java))
        }

    private class FakeBackfill(
        override val name: String,
        private val planned: Plan,
    ) : Backfill {
        var applied = false

        override fun plan() = planned

        override fun apply(plan: Plan): List<Change> {
            applied = true

            return plan.changes
        }
    }

    private val seriesScore = FakeBackfill("seriesscore", Plan(listOf(Change("m1", mapOf("white" to 1), mapOf("white" to 2))), 4))
    private val controller = AdminBackfillController(repository, listOf(seriesScore), transactionManager)

    private fun run(
        id: Long,
        runner: String,
        changes: List<Change>,
    ) = BackfillRun(
        id = id,
        runner = runner,
        mode = BackfillMode.APPLY,
        status = BackfillRunStatus.APPLIED,
        startedAt = Instant.parse("2026-09-21T10:00:00Z"),
        finishedAt = Instant.parse("2026-09-21T10:00:01Z"),
        examined = 4,
        changed = changes.size,
        changes = changes,
        buildVersion = "0.9.3",
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `the latest runs come newest first and without their changes`() {
        given(repository.findTop50ByOrderByStartedAtDesc())
            .willReturn(
                listOf(
                    run(2, "seriesscore", listOf(Change("m1", mapOf("white" to 1), mapOf("white" to 2)))),
                    run(1, "gameduration", emptyList()),
                ),
            )

        val latest = controller.latest()

        assertThat(latest.map { it.id }).containsExactly(2L, 1L)
        assertThat(latest[0].runner).isEqualTo("seriesscore")
        assertThat(latest[0].changed).isEqualTo(1)
        assertThat(latest[0].changes).isNull()
        assertThat(latest[0].startedAt).isEqualTo("2026-09-21T10:00:00Z")
        assertThat(latest[0].buildVersion).isEqualTo("0.9.3")
    }

    @Test
    fun `one run comes whole, and an unknown id is not found`() {
        val changes = listOf(Change("m1", mapOf("white" to 1), mapOf("white" to 2)))

        given(repository.findById(2L)).willReturn(Optional.of(run(2, "seriesscore", changes)))
        given(repository.findById(9L)).willReturn(Optional.empty())

        assertThat(controller.one(2L).changes).isEqualTo(changes)
        assertThatThrownBy { controller.one(9L) }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND) }
    }

    @Test
    fun `a dry run on demand is the plan, and writes nowhere`() {
        val plan = controller.dryRun("seriesscore")

        assertThat(plan.runner).isEqualTo("seriesscore")
        assertThat(plan.examined).isEqualTo(4)
        assertThat(plan.changed).isEqualTo(1)
        assertThat(plan.changes).isEqualTo(seriesScore.plan().changes)
        assertThat(seriesScore.applied).isFalse()
        verify(repository, never()).save(nn(any(BackfillRun::class.java)))
        verify(transactionManager).commit(nn(any()))
    }

    @Test
    fun `a repair nobody has is not found`() {
        assertThatThrownBy { controller.dryRun("nosuchthing") }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND) }
    }
}
