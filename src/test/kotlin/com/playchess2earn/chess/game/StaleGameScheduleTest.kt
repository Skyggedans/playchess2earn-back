package com.playchess2earn.chess.game

import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class StaleGameScheduleTest {

    private val cleanupService = mock(StaleGameCleanupService::class.java)

    private fun schedule(enabled: Boolean) =
        StaleGameSchedule(cleanupService, StaleGameProperties(enabled = enabled))

    @Test
    fun runsCleanupWhenEnabled() {
        given(cleanupService.cleanup()).willReturn(CleanupResult(AbandonSummary(0, 0, 0), ReconcileSummary(0, 0)))

        schedule(enabled = true).runScheduledCleanup()

        verify(cleanupService).cleanup()
    }

    @Test
    fun skipsCleanupWhenDisabled() {
        schedule(enabled = false).runScheduledCleanup()

        verify(cleanupService, never()).cleanup()
    }
}
