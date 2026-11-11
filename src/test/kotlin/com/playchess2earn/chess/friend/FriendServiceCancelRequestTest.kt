package com.playchess2earn.chess.friend

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.FriendshipRequestCancelledEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus

/**
 * Withdrawing a friend request you sent.
 *
 * The point of the separate method is that it must never behave like [remove]:
 * that one ends a friendship and announces it, this one retracts an unanswered
 * request and announces nothing to the addressee. The two cases the client can
 * actually reach — "it is my own pending request" and "it is not" — are what
 * these pin.
 */
class FriendServiceCancelRequestTest {

    private val friendRepository = mock(FriendRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val blocks = mock(UserBlockRepository::class.java)

    private val service = FriendService(
        friendRepository = friendRepository,
        userRepository = mock(UserRepository::class.java),
        gameRepository = mock(GameRepository::class.java),
        onlinePresenceService = mock(OnlinePresenceService::class.java),
        userSettingsRepository = mock(UserSettingsRepository::class.java),
        eventPublisher = eventPublisher,
        userBlockRepository = blocks,
    )

    private val viewer = user(1L, "viewer")
    private val target = user(2L, "target")

    private fun user(id: Long, nickname: String) = User(
        id = id,
        email = "$nickname@example.test",
        nickname = nickname,
        roles = listOf(UserRole.USER),
    )

    private fun edge(requester: User, addressee: User, status: FriendshipStatus) =
        Friendship(id = 10L, requester = requester, addressee = addressee, status = status)

    @Test
    fun `withdrawing your own pending request deletes the edge`() {
        val pending = edge(viewer, target, FriendshipStatus.PENDING)

        given(friendRepository.findEdge(1L, 2L)).willReturn(pending)

        service.cancelRequest(viewer, 2L)

        verify(friendRepository).delete(pending)
    }

    @Test
    fun `withdrawing publishes the cancellation, never a removal`() {
        given(friendRepository.findEdge(1L, 2L))
            .willReturn(edge(viewer, target, FriendshipStatus.PENDING))

        service.cancelRequest(viewer, 2L)

        val event = ArgumentCaptor.forClass(FriendshipRequestCancelledEvent::class.java)

        verify(eventPublisher).publishEvent(event.capture())

        assertThat(event.value.requesterId).isEqualTo(1L)
        assertThat(event.value.addresseeId).isEqualTo(2L)
    }

    @Test
    fun `an accepted friendship is not a request and survives`() {
        val accepted = edge(viewer, target, FriendshipStatus.ACCEPTED)

        given(friendRepository.findEdge(1L, 2L)).willReturn(accepted)

        assertThatThrownBy { service.cancelRequest(viewer, 2L) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)

        verify(friendRepository, never()).delete(accepted)
        verify(eventPublisher, never()).publishEvent(accepted)
    }

    @Test
    fun `a request addressed TO you cannot be withdrawn - that is declining`() {
        val incoming = edge(target, viewer, FriendshipStatus.PENDING)

        given(friendRepository.findEdge(1L, 2L)).willReturn(incoming)

        assertThatThrownBy { service.cancelRequest(viewer, 2L) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)

        verify(friendRepository, never()).delete(incoming)
    }

    @Test
    fun `no edge at all is a 404`() {
        given(friendRepository.findEdge(1L, 2L)).willReturn(null)

        assertThatThrownBy { service.cancelRequest(viewer, 2L) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.NOT_FOUND)
    }
}
