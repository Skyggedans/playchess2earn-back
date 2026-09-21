package com.playchess2earn.chess.backfill

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * The one guarantee a mocked transaction manager cannot prove: a repair
 * whose write failed leaves nothing of that write and does leave its record.
 * The orchestrator's transactions are real here — the test itself runs in
 * none, or the repair's write would join it and never roll back.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class BackfillOrchestrationRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var repository: BackfillRunRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @AfterEach
    fun cleanUp() {
        repository.deleteAll(
            repository.findAllByRunnerOrderByStartedAtDesc(FAILING) + repository.findAllByRunnerOrderByStartedAtDesc(MARKER),
        )
    }

    /** Writes a journal row of its own — any table would do — and then fails. */
    private val failing =
        object : Backfill {
            override val name = FAILING

            override fun plan() = Plan(listOf(Change("x", mapOf("a" to 1), mapOf("a" to 2))), 1)

            override fun apply(plan: Plan): List<Change> {
                repository.save(
                    BackfillRun(
                        runner = MARKER,
                        mode = BackfillMode.APPLY,
                        status = BackfillRunStatus.APPLIED,
                        startedAt = Instant.now(),
                        finishedAt = Instant.now(),
                        examined = 0,
                        changed = 0,
                        changes = emptyList(),
                    ),
                )

                throw IllegalStateException("counter went backwards")
            }
        }

    @Test
    fun `a repair whose write failed leaves its record and nothing of the write`() {
        val properties = BackfillProperties()
        val orchestrator = BackfillRunner(listOf(failing), properties, BackfillJournal(repository, properties, null), transactionManager)

        assertThatThrownBy { orchestrator.run(DefaultApplicationArguments()) }.isInstanceOf(IllegalStateException::class.java)

        assertThat(repository.findAllByRunnerOrderByStartedAtDesc(MARKER)).isEmpty()

        val record = repository.findAllByRunnerOrderByStartedAtDesc(FAILING).single()
        assertThat(record.status).isEqualTo(BackfillRunStatus.FAILED)
        assertThat(record.error).contains("counter went backwards")
        assertThat(record.changes).hasSize(1)
        assertThat(record.changed).isEqualTo(1)
    }

    private companion object {
        const val FAILING = "failingrepair"
        const val MARKER = "marker"
    }
}
