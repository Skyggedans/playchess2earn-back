package com.playchess2earn.chess.friend

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import java.util.Optional

/**
 * A friend request across a block (EG-734).
 *
 * Refused whichever of the two did the blocking: the blocked player cannot ask,
 * and the blocker has to unblock before they do — a request to somebody who
 * could not answer it in a message is not one worth sending.
 */
class FriendServiceBlockedRequestTest {
    private val friendRepository = mock(FriendRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val blocks = mock(UserBlockRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private val service =
        FriendService(
            friendRepository = friendRepository,
            userRepository = userRepository,
            gameRepository = mock(GameRepository::class.java),
            onlinePresenceService = mock(OnlinePresenceService::class.java),
            userSettingsRepository = mock(UserSettingsRepository::class.java),
            eventPublisher = eventPublisher,
            userBlockRepository = blocks,
        )

    private fun user(
        id: Long,
        nickname: String,
    ) = User(id = id, email = "$nickname@example.test", nickname = nickname, roles = listOf(UserRole.USER))

    @Test
    fun `a request across a block is refused and nothing is written`() {
        given(userRepository.findById(2L)).willReturn(Optional.of(user(2L, "them")))
        given(blocks.existsEitherWay(1L, 2L)).willReturn(true)

        assertThatThrownBy { service.sendRequest(user(1L, "me"), 2L) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN) }

        verify(friendRepository, never()).save(any(Friendship::class.java))
    }
}
