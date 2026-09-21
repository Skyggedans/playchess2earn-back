package com.playchess2earn.chess.backfill

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.boot.info.BuildProperties
import java.time.Instant
import java.util.Properties

/**
 * The row the journal writes: the count is the truth, the stored changes are
 * capped, and the build that ran the repair is on the row.
 */
class BackfillJournalTest {
    private val repository = mock(BackfillRunRepository::class.java)

    private fun journal(
        journalLimit: Int = 1000,
        build: BuildProperties? = BuildProperties(Properties().apply { setProperty("version", "0.9.3") }),
    ) = BackfillJournal(repository, BackfillProperties(journalLimit = journalLimit), build)

    private fun saved(): BackfillRun {
        val captor = ArgumentCaptor.forClass(BackfillRun::class.java)
        verify(repository).save(nn(captor.capture()))

        return captor.value
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun stubSave() {
        given(repository.save(nn(any(BackfillRun::class.java)))).willAnswer { invocation ->
            val run = invocation.getArgument<BackfillRun>(0)

            BackfillRun(
                id = 42L,
                runner = run.runner,
                mode = run.mode,
                status = run.status,
                startedAt = run.startedAt,
                finishedAt = run.finishedAt,
                examined = run.examined,
                changed = run.changed,
                changes = run.changes,
                error = run.error,
                buildVersion = run.buildVersion,
            )
        }
    }

    @Test
    fun `the record keeps the true count and stores the changes up to the limit`() {
        stubSave()
        val changes = (1..5).map { Change("g$it", mapOf("durationMs" to null), mapOf("durationMs" to it * 1000)) }

        journal(journalLimit = 3).record("gameduration", BackfillMode.APPLY, BackfillRunStatus.APPLIED, Instant.EPOCH, 900, changes)

        val run = saved()
        assertThat(run.changed).isEqualTo(5)
        assertThat(run.changes).hasSize(3).isEqualTo(changes.take(3))
        assertThat(run.examined).isEqualTo(900)
        assertThat(run.startedAt).isEqualTo(Instant.EPOCH)
        assertThat(run.finishedAt).isAfterOrEqualTo(Instant.EPOCH)
        assertThat(run.buildVersion).isEqualTo("0.9.3")
        assertThat(run.error).isNull()
    }

    @Test
    fun `a failure keeps its error and does not need a build to record`() {
        stubSave()

        journal(build = null).record("seriesscore", BackfillMode.APPLY, BackfillRunStatus.FAILED, Instant.EPOCH, 1, emptyList(), "boom")

        val run = saved()
        assertThat(run.status).isEqualTo(BackfillRunStatus.FAILED)
        assertThat(run.error).isEqualTo("boom")
        assertThat(run.buildVersion).isNull()
    }
}
