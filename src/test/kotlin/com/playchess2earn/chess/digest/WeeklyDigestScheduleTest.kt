package com.playchess2earn.chess.digest

import com.playchess2earn.chess.MutableClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.time.Instant
import java.time.LocalDate

/**
 * The weekly digest's run (EG-765): which week it reports, that it can be
 * switched off, and that one player's failure costs nobody else their digest.
 */
class WeeklyDigestScheduleTest {
    private val service = mock(WeeklyDigestService::class.java)

    @Test
    fun `a run on Monday reports the ISO week that just ended`() {
        given(service.recipientIds()).willReturn(listOf(1L))
        given(service.sendTo(anyLong(), nn(any(LocalDate::class.java)), nn(any(Instant::class.java))))
            .willReturn(WeeklyDigestOutcome.SENT)

        schedule(now = "2026-11-16T08:00:00Z").send()

        verify(service).sendTo(1L, LocalDate.parse("2026-11-09"), Instant.parse("2026-11-16T08:00:00Z"))
    }

    @Test
    fun `a run held up until Wednesday still reports the week before this one`() {
        given(service.recipientIds()).willReturn(listOf(1L))
        given(service.sendTo(anyLong(), nn(any(LocalDate::class.java)), nn(any(Instant::class.java))))
            .willReturn(WeeklyDigestOutcome.SENT)

        schedule(now = "2026-11-18T23:59:00Z").send()

        verify(service).sendTo(1L, LocalDate.parse("2026-11-09"), Instant.parse("2026-11-18T23:59:00Z"))
    }

    @Test
    fun `a player whose digest fails does not stop the players after them`() {
        given(service.recipientIds()).willReturn(listOf(1L, 2L, 3L))
        given(service.sendTo(anyLong(), nn(any(LocalDate::class.java)), nn(any(Instant::class.java))))
            .willReturn(WeeklyDigestOutcome.SENT)
        given(service.sendTo(nn(org.mockito.ArgumentMatchers.eq(2L)), nn(any(LocalDate::class.java)), nn(any(Instant::class.java))))
            .willThrow(IllegalStateException("boom"))

        val run = schedule().run()

        verify(service).sendTo(nn(org.mockito.ArgumentMatchers.eq(3L)), nn(any(LocalDate::class.java)), nn(any(Instant::class.java)))
        assertThat(run.sent).isEqualTo(2)
        assertThat(run.failed).isEqualTo(1)
    }

    @Test
    fun `the run counts what it skipped apart from what it sent`() {
        given(service.recipientIds()).willReturn(listOf(1L, 2L, 3L, 4L))
        given(service.sendTo(nn(org.mockito.ArgumentMatchers.eq(1L)), nn(any(LocalDate::class.java)), nn(any(Instant::class.java))))
            .willReturn(WeeklyDigestOutcome.SENT)
        given(service.sendTo(nn(org.mockito.ArgumentMatchers.eq(2L)), nn(any(LocalDate::class.java)), nn(any(Instant::class.java))))
            .willReturn(WeeklyDigestOutcome.ALREADY_SENT)
        given(service.sendTo(nn(org.mockito.ArgumentMatchers.eq(3L)), nn(any(LocalDate::class.java)), nn(any(Instant::class.java))))
            .willReturn(WeeklyDigestOutcome.NOTHING_TO_SAY)
        given(service.sendTo(nn(org.mockito.ArgumentMatchers.eq(4L)), nn(any(LocalDate::class.java)), nn(any(Instant::class.java))))
            .willReturn(WeeklyDigestOutcome.NOT_ELIGIBLE)

        val run = schedule().run()

        assertThat(run.sent).isEqualTo(1)
        assertThat(run.skipped).isEqualTo(3)
        assertThat(run.failed).isZero()
    }

    @Test
    fun `a run that cannot even read its recipients fails soft`() {
        given(service.recipientIds()).willThrow(IllegalStateException("database down"))

        val run = schedule().run()

        assertThat(run.sent).isZero()
        verify(service, never()).sendTo(anyLong(), nn(any(LocalDate::class.java)), nn(any(Instant::class.java)))
    }

    @Test
    fun `switched off, the job reads nobody and sends nothing`() {
        schedule(enabled = false).send()

        verifyNoInteractions(service)
    }

    // ---------------------------------------------------------------- fixtures

    private fun schedule(
        now: String = "2026-11-16T08:00:00Z",
        enabled: Boolean = true,
    ) = WeeklyDigestSchedule(
        weeklyDigestService = service,
        properties = WeeklyDigestProperties(enabled = enabled),
        clock = MutableClock(Instant.parse(now)),
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
