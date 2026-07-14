package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.util.Optional


class ReputationServiceTest {

    private val userRepository = mock(com.playchess2earn.chess.user.UserRepository::class.java)
    private val reputationEventRepository = mock(ReputationEventRepository::class.java)
    private val service = ReputationService(userRepository, reputationEventRepository)

    // Launders a Mockito captor (platform null) into a non-null type so the
    // Kotlin compiler does not insert a null check at the mocked call site.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(reputation: Int) = User(
        id = 1L,
        email = "u@example.com",
        nickname = "u",
        roles = listOf(UserRole.USER),
        reputation = reputation,
    )

    // The service returns the saved event, so save() must echo a non-null value.
    @Suppress("UNCHECKED_CAST")
    private fun stubSave() =
        given(reputationEventRepository.save(nn(any(ReputationEvent::class.java)))).willAnswer { it.getArgument(0) }

    @Test
    fun appliesTheDeltaAndLogsTheEvent() {
        given(userRepository.findById(1L)).willReturn(Optional.of(user(80)))
        stubSave()

        service.applyEvent(1L, -3, "Left a game without resigning", ReputationSource.AUTO, gameId = "g1")

        val savedEvent = ArgumentCaptor.forClass(ReputationEvent::class.java)
        verify(reputationEventRepository).save(nn(savedEvent.capture()))
        assertThat(savedEvent.value.delta).isEqualTo(-3)
        assertThat(savedEvent.value.source).isEqualTo(ReputationSource.AUTO)
        assertThat(savedEvent.value.reason).isEqualTo("Left a game without resigning")
        assertThat(savedEvent.value.gameId).isEqualTo("g1")

        val savedUser = ArgumentCaptor.forClass(User::class.java)
        verify(userRepository).save(nn(savedUser.capture()))
        assertThat(savedUser.value.reputation).isEqualTo(77)
    }

    @Test
    fun clampsAtTheCeiling() {
        given(userRepository.findById(1L)).willReturn(Optional.of(user(99)))
        stubSave()

        service.applyEvent(1L, 5, "Clean play", ReputationSource.AUTO)

        val savedUser = ArgumentCaptor.forClass(User::class.java)
        verify(userRepository).save(nn(savedUser.capture()))
        assertThat(savedUser.value.reputation).isEqualTo(100)
    }

    @Test
    fun clampsAtTheFloor() {
        given(userRepository.findById(1L)).willReturn(Optional.of(user(2)))
        stubSave()

        service.applyEvent(1L, -30, "Multi-accounting", ReputationSource.TRIBUNAL)

        val savedUser = ArgumentCaptor.forClass(User::class.java)
        verify(userRepository).save(nn(savedUser.capture()))
        assertThat(savedUser.value.reputation).isEqualTo(0)
    }
}
