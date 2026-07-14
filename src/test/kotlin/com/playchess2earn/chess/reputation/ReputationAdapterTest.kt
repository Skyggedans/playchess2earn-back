package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions


class ReputationAdapterTest {

    private val reputationService = mock(ReputationService::class.java)
    private val userRepository = mock(com.playchess2earn.chess.user.UserRepository::class.java)
    private val adapter = ReputationAdapter(reputationService, userRepository)

    private fun user(id: Long) =
        User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    @Test
    fun recordsAMinusThreeAutoEventForTheNamedPlayer() {
        given(userRepository.findByNickname("alice")).willReturn(user(7))

        adapter.recordLeftGame("alice", "g1")

        // Passing real values (no matchers) verifies by equals and dodges the
        // Kotlin default-argument matcher friction on primitive params.
        verify(reputationService).applyEvent(7L, -3, "Left a game without resigning", ReputationSource.AUTO, null, "g1")
    }

    @Test
    fun ignoresAnUnknownNickname() {
        given(userRepository.findByNickname("ghost")).willReturn(null)

        adapter.recordLeftGame("ghost", "g1")

        verifyNoInteractions(reputationService)
    }
}
