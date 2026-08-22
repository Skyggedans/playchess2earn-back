package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.util.Date
import java.util.Optional

class ChatMuteTest {
    private val user = User(id = 1L, email = "a@example.com", nickname = "a", roles = listOf(UserRole.USER))

    private fun mute(
        until: Date?,
        liftedAt: Date? = null,
    ) = ChatMute(user = user, reason = "r", mutedAt = Date(0), mutedUntil = until, liftedAt = liftedAt)

    @Test
    fun `a null term is permanent`() {
        assertThat(mute(until = null).isInForce(Date())).isTrue()
    }

    @Test
    fun `a run-out term stops silencing without anybody sweeping it`() {
        // Expiry is computed, not swept: no scheduler, so no window in which a
        // finished sentence still applies.
        assertThat(mute(until = Date(System.currentTimeMillis() - 1_000)).isInForce(Date())).isFalse()
        assertThat(mute(until = Date(System.currentTimeMillis() + 60_000)).isInForce(Date())).isTrue()
    }

    @Test
    fun `a lifted mute is over, term or no term`() {
        assertThat(mute(until = null, liftedAt = Date()).isInForce(Date())).isFalse()
    }
}

class ChatMuteServiceTest {
    private val chatMuteRepository = mock(ChatMuteRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val service = ChatMuteService(chatMuteRepository, userRepository)

    private val user = User(id = 1L, email = "a@example.com", nickname = "a", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        given(userRepository.findById(anyLong())).willReturn(Optional.of(user))
        given(chatMuteRepository.findAllByUserIdAndLiftedAtIsNull(anyLong())).willReturn(emptyList())
        given(chatMuteRepository.save(nn(any(ChatMute::class.java)))).willAnswer { it.getArgument(0) }
    }

    private fun standing(until: Date?) {
        given(chatMuteRepository.findAllByUserIdAndLiftedAtIsNull(anyLong()))
            .willReturn(listOf(ChatMute(user = user, reason = "old", mutedAt = Date(0), mutedUntil = until)))
    }

    @Test
    fun `it mutes until the given date`() {
        val until = Date(System.currentTimeMillis() + 7 * 86_400_000L)

        val mute = service.mute(1L, "Chat abuse confirmed by Tribunal", caseId = 5L, until = until)

        assertThat(mute).isNotNull
        assertThat(mute!!.mutedUntil).isEqualTo(until)
        assertThat(mute.caseId).isEqualTo(5L)
    }

    @Test
    fun `an account that already stands muted keeps its existing mute`() {
        standing(until = Date(System.currentTimeMillis() + 60_000))

        val mute = service.mute(1L, "new", caseId = 9L, until = Date())

        assertThat(mute!!.reason).isEqualTo("old")

        verify(chatMuteRepository, never()).save(nn(any(ChatMute::class.java)))
    }

    @Test
    fun `re-resolving one case does not stack a second sentence`() {
        given(chatMuteRepository.existsByCaseId(5L)).willReturn(true)

        assertThat(service.mute(1L, "r", caseId = 5L, until = Date())).isNull()

        verify(chatMuteRepository, never()).save(nn(any(ChatMute::class.java)))
    }

    @Test
    fun `an unknown user yields null rather than an exception`() {
        // It runs inside the verdict's transaction: throwing here would roll
        // back the case status, the reputation event and the publish with it.
        given(userRepository.findById(anyLong())).willReturn(Optional.empty())

        assertThat(service.mute(42L, "r", caseId = null, until = null)).isNull()
    }

    @Test
    fun `when two mutes overlap, the one ending last governs`() {
        val soon = ChatMute(user = user, reason = "soon", mutedAt = Date(0), mutedUntil = Date(System.currentTimeMillis() + 1_000))
        val forever = ChatMute(user = user, reason = "forever", mutedAt = Date(0), mutedUntil = null)

        given(chatMuteRepository.findAllByUserIdAndLiftedAtIsNull(anyLong())).willReturn(listOf(soon, forever))

        assertThat(service.activeMute(1L)!!.reason).isEqualTo("forever")
    }

    @Test
    fun `an expired mute is not active`() {
        standing(until = Date(System.currentTimeMillis() - 1_000))

        assertThat(service.activeMute(1L)).isNull()
    }

    // ------------------------------------------------------------------ lift

    @Test
    fun `lift clears the mute a case created`() {
        val standing = ChatMute(id = 3L, user = user, reason = "Chat abuse confirmed by Tribunal", caseId = 104L, mutedAt = Date(0))

        given(chatMuteRepository.findByCaseIdAndLiftedAtIsNull(104L)).willReturn(standing)
        given(chatMuteRepository.save(nn(any(ChatMute::class.java)))).willAnswer { it.arguments[0] }

        val lifted = service.lift(caseId = 104L, reason = "Overturned on appeal (case #1600)")

        assertThat(lifted?.liftedAt).isNotNull()
        assertThat(lifted?.liftReason).isEqualTo("Overturned on appeal (case #1600)")
        // Same JPA trap as AccountLock: a dropped id inserts a second mute.
        assertThat(lifted?.id).isEqualTo(3L)
        assertThat(lifted?.isInForce(Date())).isFalse()
    }

    @Test
    fun `lift on a case that muted nobody is a no-op`() {
        given(chatMuteRepository.findByCaseIdAndLiftedAtIsNull(104L)).willReturn(null)

        assertThat(service.lift(caseId = 104L, reason = "Overturned on appeal")).isNull()

        verify(chatMuteRepository, never()).save(nn(any(ChatMute::class.java)))
    }
}
