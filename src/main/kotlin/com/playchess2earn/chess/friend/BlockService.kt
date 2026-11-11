package com.playchess2earn.chess.friend

import com.playchess2earn.chess.friend.dto.BlockedUserDto
import com.playchess2earn.chess.shared.event.FriendshipRemovedEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestCancelledEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestDeclinedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Blocking and unblocking a player (EG-734). See [UserBlock] for what a block
 * closes and what it leaves alone.
 */
@Service
class BlockService(
    private val userBlockRepository: UserBlockRepository,
    private val friendRepository: FriendRepository,
    private val userRepository: UserRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /**
     * Blocks [targetId] for [viewer], and ends whatever already ties the two.
     *
     * A friendship or a request either way goes with it, each through the
     * event its ordinary ending publishes, so the bell and the friends list
     * are told the same thing they would be had it ended by hand: a "friend"
     * who cannot be messaged is a contradiction the list would go on showing.
     *
     * Idempotent: blocking somebody already blocked changes nothing.
     */
    @Transactional
    fun block(
        viewer: User,
        targetId: Long,
    ) {
        val viewerId = viewer.id!!

        if (viewerId == targetId) {
            throw ApiException(HttpStatus.BAD_REQUEST, "You cannot block yourself")
        }

        if (userRepository.findById(targetId).isEmpty) {
            throw ApiException(HttpStatus.NOT_FOUND, "User not found")
        }

        userBlockRepository.insertIfAbsent(blockerId = viewerId, blockedId = targetId)

        val edge = friendRepository.findEdge(viewerId, targetId) ?: return

        friendRepository.delete(edge)

        eventPublisher.publishEvent(
            when {
                edge.status == FriendshipStatus.ACCEPTED -> FriendshipRemovedEvent(viewerId, targetId, edge.id)
                edge.requester.id == viewerId -> FriendshipRequestCancelledEvent(viewerId, targetId)
                else -> FriendshipRequestDeclinedEvent(targetId, viewerId, edge.id)
            },
        )
    }

    /** Unblocks. Nothing a block ended comes back: the two start from strangers. */
    @Transactional
    fun unblock(
        viewer: User,
        targetId: Long,
    ) {
        userBlockRepository.deleteByBlockerIdAndBlockedId(viewer.id!!, targetId)
    }

    /** The players [viewer] has blocked, newest first — theirs alone to read. */
    @Transactional(readOnly = true)
    fun blockedBy(viewer: User): List<BlockedUserDto> =
        userBlockRepository.findBlockedUsers(viewer.id!!).map {
            BlockedUserDto(id = it.id!!, nickname = it.nickname, rating = it.rating, avatarUrl = it.avatarUrl)
        }
}
