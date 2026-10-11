package com.playchess2earn.chess.backfill

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.isNull
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.slf4j.LoggerFactory
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import java.time.Duration

/**
 * The orchestrator owns the mode, the transaction and the record; a repair
 * owns its two halves. What is pinned here is the contract between them:
 * off means not even planned, a dry run means planned and journalled and
 * nothing written, an apply means written and journalled with what was
 * actually written, and a failure means journalled and still fatal.
 */
class BackfillRunnerTest {
    private val journal = mock(BackfillJournal::class.java)
    private val transactionManager =
        mock(PlatformTransactionManager::class.java).also {
            given(it.getTransaction(any())).willReturn(mock(TransactionStatus::class.java))
        }

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(BackfillRunner::class.java) as Logger

    @BeforeEach
    fun setUp() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
    }

    /** A repair that plans what it is told and reports every row as applied with `after` filled in. */
    private class FakeBackfill(
        override val name: String,
        private val planned: Plan,
        private val failure: RuntimeException? = null,
    ) : Backfill {
        var planCalls = 0
        var applied: Plan? = null

        override fun plan(): Plan {
            planCalls++

            return planned
        }

        override fun apply(plan: Plan): List<Change> {
            applied = plan
            failure?.let { throw it }

            return plan.changes.map { it.copy(after = it.after + ("written" to true)) }
        }
    }

    /** The cluster's backfill lock with nobody else holding it: [runHolding] runs the work at once. */
    private class FreeLock : BackfillLock {
        var waited: Duration? = null
        var isHeld = false

        override fun runHolding(
            wait: Duration,
            work: () -> Unit,
        ): Boolean {
            waited = wait
            isHeld = true

            try {
                work()
            } finally {
                isHeld = false
            }

            return true
        }
    }

    private fun change(key: String) = Change(key, mapOf("score" to 0), mapOf("score" to 1))

    private fun runner(
        vararg backfills: Backfill,
        mode: BackfillMode = BackfillMode.APPLY,
        overrides: Map<String, BackfillMode> = emptyMap(),
        lock: BackfillLock = FreeLock(),
        lockWait: Duration = Duration.ofMinutes(5),
    ) = BackfillRunner(
        backfills.toList(),
        BackfillProperties(mode = mode, runners = overrides, lockWait = lockWait),
        journal,
        transactionManager,
        lock,
    )

    private fun run(runner: BackfillRunner) = runner.run(DefaultApplicationArguments())

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** Mockito's `eq` returns null for the matcher; a Kotlin parameter that is not nullable needs it cast through. */
    private fun <T> eq(value: T): T = nn(org.mockito.ArgumentMatchers.eq(value))

    @Test
    fun `every repair is planned and applied inside the cluster lock, waited for as long as configured`() {
        val lock = FreeLock()
        val heldWhile = mutableListOf<String>()
        val repair =
            object : Backfill {
                override val name = "gameduration"

                override fun plan(): Plan {
                    if (lock.isHeld) heldWhile += "plan"

                    return Plan(listOf(change("g1")), 1)
                }

                override fun apply(plan: Plan): List<Change> {
                    if (lock.isHeld) heldWhile += "apply"

                    return plan.changes
                }
            }

        run(runner(repair, lock = lock, lockWait = Duration.ofSeconds(90)))

        assertThat(heldWhile).containsExactly("plan", "apply")
        assertThat(lock.waited).isEqualTo(Duration.ofSeconds(90))
    }

    @Test
    fun `a replica that cannot get the lock in time plans nothing, journals nothing and says so`() {
        // The other replica is running them, or is stuck: either way this one
        // must not plan beside it, and the boot goes on without the repairs.
        val repair = FakeBackfill("ratinghistory", Plan(listOf(change("user:1")), 1))

        run(runner(repair, lock = { _, _ -> false }))

        assertThat(repair.planCalls).isZero()
        verifyNoInteractions(journal)
        assertThat(appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage })
            .singleElement()
            .asString()
            .contains("skipped", "PT5M")
    }

    @Test
    fun `a repair switched off is not even planned`() {
        val repair = FakeBackfill("seriesscore", Plan(listOf(change("g1")), 1))

        run(runner(repair, mode = BackfillMode.OFF))

        assertThat(repair.planCalls).isZero()
        assertThat(repair.applied).isNull()
        verifyNoInteractions(journal)
    }

    @Test
    fun `a dry run journals the plan and writes nothing`() {
        val plan = Plan(listOf(change("g1"), change("g2")), 7)
        val repair = FakeBackfill("seriesscore", plan)

        run(runner(repair, mode = BackfillMode.DRY_RUN))

        assertThat(repair.applied).isNull()
        verify(
            journal,
        ).record(eq("seriesscore"), eq(BackfillMode.DRY_RUN), eq(BackfillRunStatus.PLANNED), nn(any()), eq(7), eq(plan.changes), isNull())
    }

    @Test
    fun `an applied repair journals what it actually changed`() {
        val plan = Plan(listOf(change("g1")), 3)
        val repair = FakeBackfill("seriesscore", plan)

        run(runner(repair))

        assertThat(repair.applied).isEqualTo(plan)
        verify(journal).record(
            eq("seriesscore"),
            eq(BackfillMode.APPLY),
            eq(BackfillRunStatus.APPLIED),
            nn(any()),
            eq(3),
            eq(listOf(Change("g1", mapOf("score" to 0), mapOf("score" to 1, "written" to true)))),
            isNull(),
        )
        // Two transactions: the read-only one the plan ran in, and the write.
        verify(transactionManager, times(2)).commit(nn(any()))
    }

    @Test
    fun `the plan is read in a read-only transaction, the write in one that is not`() {
        run(runner(FakeBackfill("seriesscore", Plan(listOf(change("g1")), 1))))

        val definitions = ArgumentCaptor.forClass(TransactionDefinition::class.java)
        verify(transactionManager, times(2)).getTransaction(definitions.capture())
        assertThat(definitions.allValues.map { it.isReadOnly }).containsExactly(true, false)
    }

    @Test
    fun `a journal that cannot be written does not replace the repair's own failure`() {
        // The most likely reason a repair just failed is the database; the
        // journal fails the same way, and the operator must still see the cause.
        val repair = FakeBackfill("seriesscore", Plan(listOf(change("g1")), 1), failure = IllegalStateException("counter went backwards"))
        val journalDown = IllegalStateException("journal: connection is closed")

        given(journal.record(anyString(), nn(any()), nn(any()), nn(any()), anyInt(), nn(any()), nn(any()))).willThrow(journalDown)

        assertThatThrownBy { run(runner(repair)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("counter went backwards")
            .satisfies({ assertThat(it.suppressed).containsExactly(journalDown) })
    }

    @Test
    fun `a journal that cannot be written does not fail a boot whose repair committed`() {
        val repair = FakeBackfill("seriesscore", Plan(listOf(change("g1")), 1))

        given(journal.record(anyString(), nn(any()), nn(any()), nn(any()), anyInt(), nn(any()), isNull()))
            .willThrow(IllegalStateException("journal: connection is closed"))

        run(runner(repair))

        assertThat(repair.applied).isNotNull()
        assertThat(appender.list.map { it.formattedMessage }).anySatisfy { assertThat(it).contains("journal could not be written") }
    }

    @Test
    fun `a boot that does not apply every repair says so once`() {
        run(runner(FakeBackfill("seriesscore", Plan.NOTHING), overrides = mapOf("seriesscore" to BackfillMode.OFF)))

        assertThat(appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage })
            .singleElement()
            .asString()
            .contains("APPLY", "seriesscore")
    }

    @Test
    fun `a repair with nothing to change leaves no record`() {
        val repair = FakeBackfill("gameduration", Plan(emptyList(), 120))

        run(runner(repair))

        assertThat(repair.planCalls).isEqualTo(1)
        assertThat(repair.applied).isNull()
        verifyNoInteractions(journal)
    }

    @Test
    fun `a repair that fails is journalled as failed and still fails the boot`() {
        // The record is the one thing that must survive the rollback, which is
        // why the journal writes in its own transaction (BackfillJournal).
        val plan = Plan(listOf(change("g1")), 1)
        val repair = FakeBackfill("seriesscore", plan, failure = IllegalStateException("counter went backwards"))

        assertThatThrownBy { run(runner(repair)) }.isInstanceOf(IllegalStateException::class.java)

        verify(journal).record(
            eq("seriesscore"),
            eq(BackfillMode.APPLY),
            eq(BackfillRunStatus.FAILED),
            nn(any()),
            eq(1),
            eq(plan.changes),
            eq("java.lang.IllegalStateException: counter went backwards"),
        )
        verify(transactionManager).rollback(nn(any()))
    }

    @Test
    fun `a per-repair override beats the default`() {
        val repair = FakeBackfill("ratinghistory", Plan(listOf(change("user:1")), 1))

        run(runner(repair, mode = BackfillMode.APPLY, overrides = mapOf("ratinghistory" to BackfillMode.DRY_RUN)))

        assertThat(repair.applied).isNull()
        verify(
            journal,
        ).record(eq("ratinghistory"), eq(BackfillMode.DRY_RUN), eq(BackfillRunStatus.PLANNED), nn(any()), anyInt(), nn(any()), isNull())
    }

    @Test
    fun `repairs run in name order, whatever order Spring found them in`() {
        val order = mutableListOf<String>()
        val second =
            object : Backfill {
                override val name = "seriesscore"

                override fun plan(): Plan {
                    order += name

                    return Plan.NOTHING
                }

                override fun apply(plan: Plan) = plan.changes
            }
        val first =
            object : Backfill {
                override val name = "gameduration"

                override fun plan(): Plan {
                    order += name

                    return Plan.NOTHING
                }

                override fun apply(plan: Plan) = plan.changes
            }

        run(runner(second, first))

        assertThat(order).containsExactly("gameduration", "seriesscore")
    }

    @Test
    fun `the log shows fifty changes and counts the rest`() {
        val plan = Plan((1..60).map { change("g$it") }, 60)

        run(runner(FakeBackfill("gameduration", plan), mode = BackfillMode.DRY_RUN))

        val lines = appender.list.map { it.formattedMessage }
        assertThat(lines.filter { it.startsWith("Backfill gameduration | g") }).hasSize(50)
        assertThat(lines).anySatisfy { assertThat(it).contains("and 10 more") }
        assertThat(lines).anySatisfy { assertThat(it).contains("score: 0 → 1") }
        verify(journal).record(anyString(), nn(any()), nn(any()), nn(any()), eq(60), nn(any()), isNull())
        verify(journal, never()).record(anyString(), nn(any()), eq(BackfillRunStatus.APPLIED), nn(any()), anyInt(), nn(any()), isNull())
    }
}
