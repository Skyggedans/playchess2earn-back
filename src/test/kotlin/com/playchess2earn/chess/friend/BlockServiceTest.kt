package com.playchess2earn.chess.friend

import com.playchess2earn.chess.shared.event.FriendshipRemovedEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestCancelledEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestDeclinedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import java.util.Optional

/**
 * Blocking a player (EG-734).
 *
 * A block is the blocker's alone: one row, written once, removed by them. What
 * it has to take with it is whatever already ties the two — a friendship, or a
 * request either way — because a "friend" who cannot message you is a
 * contradiction the friends list would go on showing.
 */
class BlockServiceTest {
    private val blocks = mock(UserBlockRepository::class.java)
    private val friends = mock(FriendRepository::class.java)
    private val users = mock(UserRepository::class.java)
    private val events = mock(ApplicationEventPublisher::class.java)

    private val service = BlockService(blocks, friends, users, events)

    private val me = user(1L, "me")
    private val them = user(2L, "them")

    private fun user(
        id: Long,
        nickname: String,
    ) = User(id = id, email = "$nickname@example.test", nickname = nickname, roles = listOf(UserRole.USER))

    private fun edge(
        requester: User,
        addressee: User,
        status: FriendshipStatus,
    ) = Friendship(id = 10L, requester = requester, addressee = addressee, status = status)

    @Test
    fun `blocking writes the block`() {
        given(users.findById(2L)).willReturn(Optional.of(them))

        service.block(me, 2L)

        verify(blocks).insertIfAbsent(blockerId = 1L, blockedId = 2L)
    }

    @Test
    fun `nobody blocks themselves, and nobody blocks an account that does not exist`() {
        assertThatThrownBy { service.block(me, 1L) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST) }

        given(users.findById(9L)).willReturn(Optional.empty())

        assertThatThrownBy { service.block(me, 9L) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND) }

        verifyNoInteractions(blocks)
    }

    @Test
    fun `blocking a friend ends the friendship`() {
        val friendship = edge(them, me, FriendshipStatus.ACCEPTED)

        given(users.findById(2L)).willReturn(Optional.of(them))
        given(friends.findEdge(1L, 2L)).willReturn(friendship)

        service.block(me, 2L)

        verify(friends).delete(friendship)
        verify(events).publishEvent(FriendshipRemovedEvent(1L, 2L, 10L))
    }

    @Test
    fun `blocking somebody who asked to be a friend declines the request`() {
        val request = edge(them, me, FriendshipStatus.PENDING)

        given(users.findById(2L)).willReturn(Optional.of(them))
        given(friends.findEdge(1L, 2L)).willReturn(request)

        service.block(me, 2L)

        verify(friends).delete(request)
        verify(events).publishEvent(FriendshipRequestDeclinedEvent(2L, 1L, 10L))
    }

    @Test
    fun `blocking somebody the blocker had asked withdraws that request`() {
        val request = edge(me, them, FriendshipStatus.PENDING)

        given(users.findById(2L)).willReturn(Optional.of(them))
        given(friends.findEdge(1L, 2L)).willReturn(request)

        service.block(me, 2L)

        verify(friends).delete(request)
        verify(events).publishEvent(FriendshipRequestCancelledEvent(1L, 2L))
    }

    @Test
    fun `unblocking removes the block and touches nothing else`() {
        service.unblock(me, 2L)

        verify(blocks).deleteByBlockerIdAndBlockedId(1L, 2L)
        verify(friends, never()).delete(org.mockito.ArgumentMatchers.any(Friendship::class.java))
    }

    @Test
    fun `the list is the blocker's own, as the people they can unblock`() {
        given(blocks.findBlockedUsers(1L)).willReturn(listOf(them))

        assertThat(service.blockedBy(me))
            .extracting("id", "nickname")
            .containsExactly(org.assertj.core.groups.Tuple.tuple(2L, "them"))
    }
}
