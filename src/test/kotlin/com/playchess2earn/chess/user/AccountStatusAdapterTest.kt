package com.playchess2earn.chess.user

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.util.Optional

/**
 * Whether an account may hold a session, as the `session` module asks it
 * (EG-540). `enabled = false` means closed: V118 opened the Google accounts
 * that were never flagged, so nothing else sits at false.
 */
class AccountStatusAdapterTest {
    private val userRepository = mock(UserRepository::class.java)

    private val adapter = AccountStatusAdapter(userRepository)

    @Test
    fun `an open account is open`() {
        given(userRepository.findById(7L)).willReturn(Optional.of(user(enabled = true)))

        assertThat(adapter.isOpen(7L)).isTrue()
    }

    @Test
    fun `a closed account is not`() {
        given(userRepository.findById(7L)).willReturn(Optional.of(user(enabled = false)))

        assertThat(adapter.isOpen(7L)).isFalse()
    }

    /** Nobody to sign in: a session for a missing row would belong to no one. */
    @Test
    fun `an account that does not exist is not open either`() {
        given(userRepository.findById(7L)).willReturn(Optional.empty())

        assertThat(adapter.isOpen(7L)).isFalse()
    }

    private fun user(enabled: Boolean) =
        User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = enabled)
}
