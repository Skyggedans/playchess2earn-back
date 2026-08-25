package com.playchess2earn.chess.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Instant


class MaintenanceWindowServiceTest {
    private val repository = mock(MaintenanceWindowRepository::class.java)
    private val service = MaintenanceWindowService(repository)

    private fun <T> nn(value: T?): T = value as T

    private val startedAt: Instant = Instant.parse("2026-08-25T06:00:00Z")

    private fun open(id: Long = 1) =
        MaintenanceWindow(id = id, startedAt = startedAt, note = "Index rebuild", openedBy = "root")

    private fun captureSaved(): MaintenanceWindow {
        val saved = ArgumentCaptor.forClass(MaintenanceWindow::class.java)

        verify(repository).save(nn(saved.capture()))

        return saved.value
    }

    @Test
    fun `opening with nothing in force starts a window that is still open`() {
        given(repository.findFirstByEndedAtIsNullOrderByStartedAtDesc()).willReturn(null)
        given(repository.save(nn(any(MaintenanceWindow::class.java)))).willAnswer { it.arguments[0] }

        service.open(endsAt = startedAt.plusSeconds(1500), note = "Index rebuild", openedBy = "root")

        val saved = captureSaved()

        assertThat(saved.endedAt).isNull()
        assertThat(saved.endsAt).isEqualTo(startedAt.plusSeconds(1500))
        assertThat(saved.openedBy).isEqualTo("root")
    }

    /**
     * Two overlapping open records would make "was the platform down then?"
     * ambiguous, and there is only one platform.
     */
    @Test
    fun `opening while already down updates the estimate instead of starting a second window`() {
        given(repository.findFirstByEndedAtIsNullOrderByStartedAtDesc()).willReturn(open())
        given(repository.save(nn(any(MaintenanceWindow::class.java)))).willAnswer { it.arguments[0] }

        service.open(endsAt = startedAt.plusSeconds(3600), note = "Taking longer", openedBy = "someone-else")

        val saved = captureSaved()

        assertThat(saved.id).isEqualTo(1L)
        assertThat(saved.startedAt).isEqualTo(startedAt)
        assertThat(saved.endsAt).isEqualTo(startedAt.plusSeconds(3600))
        assertThat(saved.endedAt).isNull()
        assertThat(saved.openedBy).isEqualTo("root")
    }

    @Test
    fun `closing stamps the end without moving the start`() {
        given(repository.findFirstByEndedAtIsNullOrderByStartedAtDesc()).willReturn(open())
        given(repository.save(nn(any(MaintenanceWindow::class.java)))).willAnswer { it.arguments[0] }

        service.close()

        val saved = captureSaved()

        assertThat(saved.id).isEqualTo(1L)
        assertThat(saved.startedAt).isEqualTo(startedAt)
        assertThat(saved.endedAt).isNotNull()
    }

    /** This is the call somebody makes in a hurry; it must not fail on a repeat. */
    @Test
    fun `closing when nothing is open does nothing`() {
        given(repository.findFirstByEndedAtIsNullOrderByStartedAtDesc()).willReturn(null)

        assertThat(service.close()).isNull()

        verify(repository, never()).save(nn(any(MaintenanceWindow::class.java)))
    }
}
