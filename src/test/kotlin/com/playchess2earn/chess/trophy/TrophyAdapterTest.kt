package com.playchess2earn.chess.trophy

import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify


class TrophyAdapterTest {

    private val trophyService = mock(TrophyService::class.java)
    private val adapter = TrophyAdapter(trophyService)

    @Test
    fun marksTheFinishersTrophiesStale() {
        adapter.recordGameFinished(7)

        verify(trophyService).markStale(7)
    }

    @Test
    fun swallowsFailuresSoATrophyBugCannotBreakTheGameFinishPath() {
        willThrow(RuntimeException("boom")).given(trophyService).markStale(7)

        // A missed mark self-heals: the read path's TTL recomputes it anyway.
        assertThatCode { adapter.recordGameFinished(7) }.doesNotThrowAnyException()
    }
}
