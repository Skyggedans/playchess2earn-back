package com.playchess2earn.chess.game

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

class AdminGameControllerTest {

    private val cleanupService = mock(StaleGameCleanupService::class.java)
    private val controller = AdminGameController(cleanupService)

    @Test
    fun cleanupReturnsTheServiceResult() {
        val result = CleanupResult(AbandonSummary(3, 1, 0), ReconcileSummary(2, 0))
        given(cleanupService.cleanup()).willReturn(result)

        assertThat(controller.cleanup()).isEqualTo(result)
    }
}
