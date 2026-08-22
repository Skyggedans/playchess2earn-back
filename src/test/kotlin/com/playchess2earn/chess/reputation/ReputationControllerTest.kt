package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.reputation.dto.ReputationDto
import com.playchess2earn.chess.reputation.dto.ReputationEventDto
import com.playchess2earn.chess.shared.reputation.ReputationBand
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock


class ReputationControllerTest {

    private val queryService = mock(ReputationQueryService::class.java)
    private val controller = ReputationController(queryService)

    @Test
    fun reputationDelegatesToTheQueryService() {
        val dto = ReputationDto(85, ReputationBand.GOOD, emptyList())
        given(queryService.getReputation(1L)).willReturn(dto)

        assertThat(controller.reputation(1L)).isEqualTo(dto)
    }

    @Test
    fun eventsDelegatesToTheQueryService() {
        val events = listOf(
            ReputationEventDto(1L, -3, "Left a game without resigning", ReputationSource.AUTO, null, "g1", 0L),
        )
        given(queryService.getEvents(1L)).willReturn(events)

        assertThat(controller.events(1L)).isEqualTo(events)
    }
}
