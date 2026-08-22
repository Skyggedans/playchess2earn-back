package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.shared.reputation.ReputationBand
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.util.Date
import java.util.Optional


class ReputationQueryServiceTest {

    private val userRepository = mock(com.playchess2earn.chess.user.UserRepository::class.java)
    private val reputationEventRepository = mock(ReputationEventRepository::class.java)
    private val service = ReputationQueryService(userRepository, reputationEventRepository)

    private fun user(reputation: Int) = User(
        id = 1L,
        email = "u@example.com",
        nickname = "u",
        roles = listOf(UserRole.USER),
        reputation = reputation,
    )

    @Test
    fun reportsScoreBandAndTwelveTrendPoints() {
        given(userRepository.findById(1L)).willReturn(Optional.of(user(85)))
        given(reputationEventRepository.findAllByUserIdOrderByCreatedAtDesc(1L)).willReturn(emptyList())

        val dto = service.getReputation(1L)

        assertThat(dto.score).isEqualTo(85)
        assertThat(dto.band).isEqualTo(ReputationBand.GOOD)
        assertThat(dto.trend).hasSize(12)
        // No events -> the derived trend is flat at the current score.
        assertThat(dto.trend.map { it.score }).allMatch { it == 85 }
        // Points run oldest -> newest.
        assertThat(dto.trend).isSortedAccordingTo(compareBy { it.at })
    }

    @Test
    fun mapsEventsToDtos() {
        val event = ReputationEvent(
            user = user(80),
            delta = -3,
            reason = "Left a game without resigning",
            source = ReputationSource.AUTO,
            gameId = "g1",
        ).apply { createdAt = Date(1_700_000_000_000) }
        given(reputationEventRepository.findAllByUserIdOrderByCreatedAtDesc(1L)).willReturn(listOf(event))

        val dtos = service.getEvents(1L)

        assertThat(dtos).hasSize(1)
        assertThat(dtos[0].delta).isEqualTo(-3)
        assertThat(dtos[0].source).isEqualTo(ReputationSource.AUTO)
        assertThat(dtos[0].reason).isEqualTo("Left a game without resigning")
        assertThat(dtos[0].gameId).isEqualTo("g1")
        assertThat(dtos[0].caseId).isNull()
        assertThat(dtos[0].createdAt).isEqualTo(1_700_000_000_000)
    }
}
