package com.playchess2earn.chess.onboarding

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.util.Date

class ChessComLinkServiceTest {
    private val chessComClient = mock(ChessComClient::class.java)
    private val linkedAccountRepository = mock(LinkedChessAccountRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val service =
        ChessComLinkService(
            chessComClient,
            linkedAccountRepository,
            userService,
            ChessComProperties(),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1, email = "u1@example.com", nickname = "u1", roles = listOf(UserRole.USER))

    private fun pending(token: String = "PC2E-ABC123") =
        LinkedChessAccount(
            userId = 1,
            platform = LinkedPlatform.CHESSDOTCOM,
            externalUsername = "alice",
            status = LinkStatus.PENDING,
            challengeToken = token,
            challengeIssuedAt = Date(),
        )

    private fun statsWith(
        blitz: Int,
        games: Int,
    ) = ChessComStats(
        blitz =
            ChessComStatCategory(
                last = ChessComStatEntry(rating = blitz),
                record = ChessComRecord(win = games, loss = 0, draw = 0),
            ),
    )

    @Test
    fun verifyFreezesTheSnapshotWhenTheTokenIsInTheProfile() {
        given(linkedAccountRepository.findByUserIdAndPlatform(1L, LinkedPlatform.CHESSDOTCOM))
            .willReturn(pending())
        given(chessComClient.profile("alice"))
            .willReturn(ChessComProfile(username = "alice", location = "London · PC2E-ABC123"))
        given(chessComClient.stats("alice")).willReturn(statsWith(blitz = 1600, games = 40))
        given(linkedAccountRepository.save(nn(org.mockito.Mockito.any(LinkedChessAccount::class.java))))
            .willAnswer { it.arguments[0] }

        val result = service.verify(user)

        assertThat(result.verified).isTrue()
        assertThat(result.account?.username).isEqualTo("alice")

        val saved = ArgumentCaptor.forClass(LinkedChessAccount::class.java)
        verify(linkedAccountRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(LinkStatus.VERIFIED)
        assertThat(saved.value.ratingBlitz).isEqualTo(1600)

        verify(userService).linkChessDotCom(user, "alice")
    }

    @Test
    fun verifyReturnsFalseWhenTheTokenIsNotOnTheProfile() {
        given(linkedAccountRepository.findByUserIdAndPlatform(1L, LinkedPlatform.CHESSDOTCOM))
            .willReturn(pending())
        given(chessComClient.profile("alice"))
            .willReturn(ChessComProfile(username = "alice", name = "Alice", location = "London"))

        val result = service.verify(user)

        assertThat(result.verified).isFalse()
        verify(userService, never())
            .linkChessDotCom(nn(org.mockito.Mockito.any()), nn(org.mockito.Mockito.any()), org.mockito.Mockito.any())
    }

    @Test
    fun verifyRejectsAnIdentityAlreadyLinkedToAnotherPlayer() {
        given(linkedAccountRepository.findByUserIdAndPlatform(1L, LinkedPlatform.CHESSDOTCOM))
            .willReturn(pending())
        given(chessComClient.profile("alice"))
            .willReturn(ChessComProfile(username = "alice", name = "PC2E-ABC123"))
        given(
            linkedAccountRepository.existsByPlatformAndExternalUsernameIgnoreCaseAndStatusAndUserIdNot(
                LinkedPlatform.CHESSDOTCOM,
                "alice",
                LinkStatus.VERIFIED,
                1L,
            ),
        ).willReturn(true)

        assertThatThrownBy { service.verify(user) }.isInstanceOf(ApiException::class.java)
    }
}
