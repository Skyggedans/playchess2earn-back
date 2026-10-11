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
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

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

    @Autowired private lateinit var dataSource: DataSource

    @AfterEach
    fun cleanUp() {
        repository.deleteAll(listOf(FAILING, MARKER, ONCE).flatMap { repository.findAllByRunnerOrderByStartedAtDesc(it) })
    }

    private fun marker() =
        BackfillRun(
            runner = MARKER,
            mode = BackfillMode.APPLY,
            status = BackfillRunStatus.APPLIED,
            startedAt = Instant.now(),
            finishedAt = Instant.now(),
            examined = 0,
            changed = 0,
            changes = emptyList(),
        )

    /** Writes a journal row of its own — any table would do — and then fails. */
    private val failing =
        object : Backfill {
            override val name = FAILING

            override fun plan() = Plan(listOf(Change("x", mapOf("a" to 1), mapOf("a" to 2))), 1)

            override fun apply(plan: Plan): List<Change> {
                repository.save(marker())

                throw IllegalStateException("counter went backwards")
            }
        }

    @Test
    fun `a repair whose write failed leaves its record and nothing of the write`() {
        val properties = BackfillProperties()
        val orchestrator =
            BackfillRunner(listOf(failing), properties, BackfillJournal(repository, properties, null), transactionManager, PostgresBackfillLock(dataSource))

        assertThatThrownBy { orchestrator.run(DefaultApplicationArguments()) }.isInstanceOf(IllegalStateException::class.java)

        assertThat(repository.findAllByRunnerOrderByStartedAtDesc(MARKER)).isEmpty()

        val record = repository.findAllByRunnerOrderByStartedAtDesc(FAILING).single()
        assertThat(record.status).isEqualTo(BackfillRunStatus.FAILED)
        assertThat(record.error).contains("counter went backwards")
        assertThat(record.changes).hasSize(1)
        assertThat(record.changed).isEqualTo(1)
    }

    @Test
    fun `two replicas booting together apply a repair once and journal it once`() {
        // A deploy starts both at once. Unless something keeps the second out
        // until the first has committed, both plan the same missing write and
        // both apply it -- the barrier holds each plan, once it has read, until
        // the other has read too, whenever both are let in at all.
        val plansMeet = CyclicBarrier(2)

        fun replica(): BackfillRunner {
            val properties = BackfillProperties(lockWait = Duration.ofSeconds(30))
            val repair =
                object : Backfill {
                    override val name = ONCE

                    override fun plan(): Plan {
                        val written = repository.findAllByRunnerOrderByStartedAtDesc(MARKER).isNotEmpty()

                        runCatching { plansMeet.await(2, TimeUnit.SECONDS) }

                        return if (written) Plan.NOTHING else Plan(listOf(Change("marker", mapOf("written" to false), mapOf("written" to true))), 1)
                    }

                    override fun apply(plan: Plan): List<Change> {
                        repository.save(marker())

                        return plan.changes
                    }
                }

            return BackfillRunner(listOf(repair), properties, BackfillJournal(repository, properties, null), transactionManager, PostgresBackfillLock(dataSource))
        }

        val boots = Executors.newFixedThreadPool(2)

        try {
            listOf(replica(), replica())
                .map { replica -> boots.submit { replica.run(DefaultApplicationArguments()) } }
                .forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            boots.shutdownNow()
        }

        assertThat(repository.findAllByRunnerOrderByStartedAtDesc(MARKER)).hasSize(1)
        assertThat(repository.findAllByRunnerOrderByStartedAtDesc(ONCE).map { it.status }).containsExactly(BackfillRunStatus.APPLIED)
    }

    private companion object {
        const val FAILING = "failingrepair"
        const val MARKER = "marker"
        const val ONCE = "oncerepair"
    }
}
