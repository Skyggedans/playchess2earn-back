package com.playchess2earn.chess.friend

import com.playchess2earn.chess.friend.dto.FriendDto
import com.playchess2earn.chess.friend.dto.FriendRequestDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.FriendshipRemovedEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestAcceptedEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestCancelledEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestDeclinedEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional


@Service
class FriendService(
    private val friendRepository: FriendRepository,
    private val userRepository: UserRepository,
    private val gameRepository: GameRepository,
    private val onlinePresenceService: OnlinePresenceService,
    private val userSettingsRepository: UserSettingsRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val userBlockRepository: UserBlockRepository,
) {
    private val inProgressStatuses = GameStatus.entries.filter { it.isInProgress }

    /**
     * Accepted friends of [userId]. [viewerId] (the signed-in user, if any) is
     * used only to flag mutual friends.
     */
    fun getFriends(userId: Long, viewerId: Long?): List<FriendDto> {
        val friends = friendRepository.findAcceptedFor(userId)
            .map { it.otherSide(userId) }

        if (friends.isEmpty()) {
            return emptyList()
        }

        val friendIds = friends.mapNotNull { it.id }
        val playing = playingUserIds(friendIds)
        val online = onlinePresenceService.onlineUserIds().intersect(friendIds.toSet()) - playing

        // The viewer's own accepted friends — drives the `mutual` flag (only when
        // looking at someone else's list) and the online-status visibility check.
        val viewerFriendIds = if (viewerId == null) {
            emptySet()
        } else {
            friendRepository.findAcceptedFriendIds(viewerId).toSet()
        }
        // One read, two answers: the presence check needs `onlineVisibility` and
        // the row's Challenge button needs `challengePolicy`, and both are
        // columns of the same settings row.
        val settingsByUser = userSettingsRepository.findByUserIdIn(friendIds)
            .associateBy { it.userId }

        return friends.map { friend ->
            val id = friend.id!!

            // Online-status privacy: show real presence only to viewers this friend
            // allows (default FRIENDS); everyone else sees OFFLINE.
            val settings = settingsByUser[id]

            val visible = (settings?.onlineVisibility ?: AudiencePolicy.FRIENDS)
                .allows(isSelf = id == viewerId, isFriend = id in viewerFriendIds)

            FriendDto(
                id = id,
                nickname = friend.nickname,
                rating = friend.rating,
                avatarUrl = friend.avatarUrl,
                presence = when {
                    !visible -> FriendPresence.OFFLINE
                    id in playing -> FriendPresence.PLAYING
                    id in online -> FriendPresence.ONLINE
                    else -> FriendPresence.OFFLINE
                },
                mutual = viewerId != null && viewerId != userId && id in viewerFriendIds,
                title = friend.title,
                challengePolicy = settings?.challengePolicy ?: AudiencePolicy.EVERYONE,
            )
        }
    }

    /** The signed-in [viewerId]'s relationship to [userId], for the profile action button. */
    fun relationFor(viewerId: Long?, userId: Long): FriendRelation {
        if (viewerId == null || viewerId == userId) {
            return FriendRelation.NONE
        }

        val edge = friendRepository.findEdge(viewerId, userId) ?: return FriendRelation.NONE

        return when {
            edge.status == FriendshipStatus.ACCEPTED -> FriendRelation.FRIENDS
            edge.requester.id == viewerId -> FriendRelation.OUTGOING_PENDING
            else -> FriendRelation.INCOMING_PENDING
        }
    }

    fun getIncomingRequests(viewerId: Long): List<FriendRequestDto> =
        friendRepository.findIncomingRequests(viewerId).map { f ->
            FriendRequestDto(
                userId = f.requester.id!!,
                nickname = f.requester.nickname,
                rating = f.requester.rating,
                avatarUrl = f.requester.avatarUrl,
                createdAt = f.createdAt?.time ?: 0L,
            )
        }

    @Transactional
    fun sendRequest(viewer: User, targetId: Long) {
        if (viewer.id == targetId) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Cannot friend yourself")
        }

        val target = userRepository.findById(targetId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User not found")
        }

        // Across a block there is no request, whichever of the two did the
        // blocking (EG-734). It does not say "blocked": the refusal is the one
        // a player who takes no requests would give.
        if (userBlockRepository.existsEitherWay(viewer.id!!, targetId)) {
            throw ApiException(HttpStatus.FORBIDDEN, "This player does not accept friend requests from you")
        }

        if (friendRepository.findEdge(viewer.id!!, targetId) != null) {
            throw ApiException(HttpStatus.CONFLICT, "Already friends or request pending")
        }

        val requested = friendRepository.save(Friendship(requester = viewer, addressee = target))

        eventPublisher.publishEvent(FriendshipRequestedEvent(viewer.id!!, targetId, requested.id))
    }

    /**
     * Accept the pending request from [requesterId] to [viewer]. Returns false
     * (without re-firing side effects) when a concurrent accept already resolved
     * it, so the caller only notifies the requester once.
     */
    @Transactional
    fun accept(viewer: User, requesterId: Long): Boolean {
        val edge = pendingRequestTo(viewer.id!!, requesterId)
        val accepted = friendRepository.acceptPending(edge.id!!) > 0

        if (accepted) {
            eventPublisher.publishEvent(FriendshipRequestAcceptedEvent(requesterId, viewer.id!!, edge.id))
        }

        return accepted
    }

    @Transactional
    fun decline(viewer: User, requesterId: Long) {
        val edge = pendingRequestTo(viewer.id!!, requesterId)

        friendRepository.delete(edge)
        eventPublisher.publishEvent(FriendshipRequestDeclinedEvent(requesterId, viewer.id!!, edge.id))
    }

    /**
     * Withdraw the request [viewer] sent to [targetId].
     *
     * Its own method rather than a branch of [remove]: that one publishes
     * [FriendshipRemovedEvent], which says a friendship ended, and no friendship
     * ever existed here.
     */
    @Transactional
    fun cancelRequest(viewer: User, targetId: Long) {
        val edge = friendRepository.findEdge(viewer.id!!, targetId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such request")

        if (edge.status != FriendshipStatus.PENDING || edge.requester.id != viewer.id) {
            throw ApiException(HttpStatus.BAD_REQUEST, "No pending request to this user")
        }

        friendRepository.delete(edge)
        eventPublisher.publishEvent(FriendshipRequestCancelledEvent(viewer.id!!, targetId))
    }

    @Transactional
    fun remove(viewer: User, otherId: Long) {
        val edge = friendRepository.findEdge(viewer.id!!, otherId)
            ?.takeIf { it.status == FriendshipStatus.ACCEPTED }
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Not friends")

        friendRepository.delete(edge)
        eventPublisher.publishEvent(FriendshipRemovedEvent(viewer.id!!, otherId, edge.id))
    }

    /** The pending edge where [requesterId] asked to befriend [viewerId]. */
    private fun pendingRequestTo(viewerId: Long, requesterId: Long): Friendship {
        val edge = friendRepository.findEdge(viewerId, requesterId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such request")

        if (edge.status != FriendshipStatus.PENDING ||
            edge.addressee.id != viewerId ||
            edge.requester.id != requesterId
        ) {
            throw ApiException(HttpStatus.BAD_REQUEST, "No pending request from this user")
        }

        return edge
    }

    private fun playingUserIds(userIds: List<Long>): Set<Long> {
        val games = gameRepository.findGamesForPlayers(userIds, inProgressStatuses)
        val ids = userIds.toSet()

        return games.flatMap { listOfNotNull(it.lobby.whitePlayer?.id, it.lobby.blackPlayer?.id) }
            .filter { it in ids }
            .toSet()
    }

    private fun Friendship.otherSide(userId: Long): User =
        if (requester.id == userId) addressee else requester
}
