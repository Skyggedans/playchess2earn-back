package com.playchess2earn.chess.notification

import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.event.*
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.http.HttpStatus
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional


@Service
class NotificationService(
    private val notificationMapper: NotificationMapper,
    private val notificationRepository: NotificationRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val userService: UserService,
    private val userRepository: UserRepository,
    private val lobbyRepository: LobbyRepository,
    private val lobbyService: LobbyService,
    private val friendService: FriendService,
    @param:Lazy private val self: NotificationService,
)  {
    fun getById(authentication: Authentication, id: Long): StompNotificationDto {
        val user = userService.getAuthenticatedUser(authentication)
        val notification = notificationRepository
            .findByIdAndToUserId(id, user.id!!)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        return notificationMapper.mapToStompDto(notification)
    }

    fun getAllUnread(authentication: Authentication): List<StompNotificationDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return getAllUnread(user.id!!)
    }

    fun getAllUnread(userId: Long): List<StompNotificationDto> =
        notificationRepository
            .findAllByToUserIdAndRead(userId, false)
            .map { notification ->
                notificationMapper.mapToStompDto(notification)
            }

    @Transactional
    fun delete(authentication: Authentication, id: Long) {
        val user = userService.getAuthenticatedUser(authentication)
        val notification = notificationRepository
            .findByIdAndToUserId(id, user.id!!)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        notificationRepository.delete(notification)
    }

    @Transactional
    fun deleteAll(authentication: Authentication) {
        val user = userService.getAuthenticatedUser(authentication)

        notificationRepository.deleteByToUserId(user.id!!)
    }

    @Transactional
    fun accept(authentication: Authentication, id: Long) {
        val user = userService.getAuthenticatedUser(authentication)
        val notification = notificationRepository.findByIdAndToUserId(id, user.id!!)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        when (notification.type) {
            NotificationType.INVITE_TO_GAME -> {
                // Same path as accepting from the challenges panel: reserves the
                // accepter's stake, seats them and starts the game. The
                // GAME_ACCEPTED reply to the challenger is sent by
                // onLobbyGameAccepted.
                lobbyService.acceptGame(user, notification.lobbyGame!!.id)
            }

            NotificationType.FRIENDSHIP_REQUESTED -> {
                // The FRIENDSHIP_ACCEPTED reply to the requester is sent by
                // onFriendshipRequestAccepted, so accepting from the bell and
                // from the friends screen notify the requester identically.
                friendService.accept(user, notification.fromUser!!.id!!)
            }

            else -> {}
        }

        notificationRepository.delete(notification)
    }

    @Transactional
    fun decline(authentication: Authentication, id: Long) {
        val user = userService.getAuthenticatedUser(authentication)
        val notification = notificationRepository
            .findByIdAndToUserId(id, user.id!!)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        when (notification.type) {
            NotificationType.GAME_ACCEPTED,
            NotificationType.INVITE_TO_GAME -> {
                val game = notification.lobbyGame!!

                eventPublisher.publishEvent(NotificationInviteDeclinedEvent(user.id!!, game.id))
            }

            NotificationType.FRIENDSHIP_REQUESTED -> {
                friendService.decline(user, notification.fromUser!!.id!!)
            }

            else -> {}
        }

        notificationRepository.delete(notification)
    }

    fun sendAllUnread(userId: Long) {
        val notifications = getAllUnread(userId)

        eventPublisher.publishEvent(StompSendToUserEvent(userId.toString(), USER_NOTIFICATIONS, notifications))
    }

    @ApplicationModuleListener
    fun onLobbyGameInvited(event: LobbyGameInvitedEvent) {
        val toUser = userRepository.findById(event.invitedUserId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.invitedUserId} not found")
        }
        val game = lobbyRepository.findById(event.lobbyGameId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Lobby game ${event.lobbyGameId} not found")
        }

        self.sendInviteToGame(toUser, game)
    }

    @ApplicationModuleListener
    fun onLobbyGameAccepted(event: LobbyGameAcceptedEvent) {
        val byUser = userRepository.findById(event.acceptedByUserId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.acceptedByUserId} not found")
        }
        val game = lobbyRepository.findById(event.lobbyGameId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Lobby game ${event.lobbyGameId} not found")
        }

        self.deleteInviteNotifications(game.id)
        self.sendGameAccepted(byUser, game)
    }

    @ApplicationModuleListener
    fun onLobbyGameCanceled(event: LobbyGameCanceledEvent) {
        val game = lobbyRepository.findById(event.lobbyGameId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Lobby game ${event.lobbyGameId} not found")
        }

        self.deleteInviteNotifications(game.id)

        // A challenge cancelled by the challenged user is a decline — tell the
        // challenger. Cancelled by the challenger themselves needs no reply.
        if (game.type == GameType.CHALLENGE && event.canceledByUserId != game.creator.id) {
            val byUser = userRepository.findById(event.canceledByUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.canceledByUserId} not found")
            }

            self.sendGameDeclined(byUser, game)
        }
    }

    @ApplicationModuleListener
    fun onFriendshipRequested(event: FriendshipRequestedEvent) {
        val fromUser = userRepository.findById(event.requesterId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.requesterId} not found")
        }
        val toUser = userRepository.findById(event.addresseeId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.addresseeId} not found")
        }

        self.sendFriendshipRequest(fromUser, toUser)
    }

    @ApplicationModuleListener
    fun onFriendshipRequestAccepted(event: FriendshipRequestAcceptedEvent) {
        deleteRequestNotifications(toUserId = event.addresseeId, fromUserId = event.requesterId)

        val requester = userRepository.findById(event.requesterId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.requesterId} not found")
        }
        val addressee = userRepository.findById(event.addresseeId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.addresseeId} not found")
        }

        self.sendFriendshipAccepted(addressee, requester)
    }

    @ApplicationModuleListener
    fun onFriendshipRequestDeclined(event: FriendshipRequestDeclinedEvent) {
        deleteRequestNotifications(toUserId = event.addresseeId, fromUserId = event.requesterId)

        val byUser = userRepository.findById(event.addresseeId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.addresseeId} not found")
        }
        val toUser = userRepository.findById(event.requesterId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.requesterId} not found")
        }

        self.sendFriendshipDeclined(byUser, toUser)
    }

    @ApplicationModuleListener
    fun onFriendshipRemoved(event: FriendshipRemovedEvent) {
        val byUser = userRepository.findById(event.removedByUserId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.removedByUserId} not found")
        }
        val toUser = userRepository.findById(event.otherUserId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.otherUserId} not found")
        }

        self.sendFriendshipRemoved(byUser, toUser)
    }

    @ApplicationModuleListener
    fun onFollowed(event: FollowedEvent) {
        val fromUser = userRepository.findById(event.followerId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.followerId} not found")
        }
        val toUser = userRepository.findById(event.followeeId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User ${event.followeeId} not found")
        }

        self.sendFollowed(fromUser, toUser)
    }

    /**
     * Drop the addressee's incoming-request notification once the request is
     * resolved, so the bell card (and its live Accept/Decline buttons) doesn't
     * linger after the request was handled from the friends screen — the other
     * accept surface. A no-op when the bell path already deleted it.
     */
    private fun deleteRequestNotifications(toUserId: Long, fromUserId: Long) {
        notificationRepository
            .findAllByToUserIdAndFromUserIdAndType(toUserId, fromUserId, NotificationType.FRIENDSHIP_REQUESTED)
            .forEach(notificationRepository::delete)
    }

    @Transactional
    fun sendFriendshipRequest(fromUser: User, toUser: User) {
        val notification = notificationRepository.saveAndFlush(
            Notification(
                type = NotificationType.FRIENDSHIP_REQUESTED,
                fromUser = fromUser,
                toUser = toUser,
            )
        )

        val notifications = listOf(notificationMapper.mapToStompDto(notification))

        eventPublisher.publishEvent(StompSendToUserEvent(toUser.id.toString(), USER_NOTIFICATIONS, notifications))
    }

    @Transactional
    fun sendFriendshipAccepted(byUser: User, toUser: User) {
        val notification = notificationRepository.saveAndFlush(
            Notification(
                type = NotificationType.FRIENDSHIP_ACCEPTED,
                fromUser = byUser,
                toUser = toUser,
            )
        )

        val notifications = listOf(notificationMapper.mapToStompDto(notification))

        eventPublisher.publishEvent(StompSendToUserEvent(toUser.id.toString(), USER_NOTIFICATIONS, notifications))
    }

    @Transactional
    fun sendFriendshipRemoved(byUser: User, toUser: User) {
        val notification = notificationRepository.saveAndFlush(
            Notification(
                type = NotificationType.FRIENDSHIP_REMOVED,
                fromUser = byUser,
                toUser = toUser,
            )
        )

        val notifications = listOf(notificationMapper.mapToStompDto(notification))

        eventPublisher.publishEvent(StompSendToUserEvent(toUser.id.toString(), USER_NOTIFICATIONS, notifications))
    }

    @Transactional
    fun sendFriendshipDeclined(byUser: User, toUser: User) {
        val notification = notificationRepository.saveAndFlush(
            Notification(
                type = NotificationType.FRIENDSHIP_DECLINED,
                fromUser = byUser,
                toUser = toUser,
            )
        )

        val notifications = listOf(notificationMapper.mapToStompDto(notification))

        eventPublisher.publishEvent(StompSendToUserEvent(toUser.id.toString(), USER_NOTIFICATIONS, notifications))
    }

    @Transactional
    fun sendFollowed(byUser: User, toUser: User) {
        val notification = notificationRepository.saveAndFlush(
            Notification(
                type = NotificationType.FOLLOWED,
                fromUser = byUser,
                toUser = toUser,
            )
        )

        val notifications = listOf(notificationMapper.mapToStompDto(notification))

        eventPublisher.publishEvent(StompSendToUserEvent(toUser.id.toString(), USER_NOTIFICATIONS, notifications))
    }

    /**
     * Drop the challenged user's still-open invite card once the challenge is
     * resolved (accepted from any surface, declined, or cancelled by the
     * challenger), so the bell doesn't keep offering Accept for a game that
     * already started or no longer exists. A no-op when the bell path already
     * deleted it.
     */
    @Transactional
    fun deleteInviteNotifications(lobbyGameId: String) {
        notificationRepository
            .findAllByLobbyGameIdAndType(lobbyGameId, NotificationType.INVITE_TO_GAME)
            .forEach(notificationRepository::delete)
    }

    @Transactional
    fun sendGameDeclined(byUser: User, game: LobbyGame) {
        val notification = notificationRepository.saveAndFlush(
            Notification(
                type = NotificationType.GAME_DECLINED,
                fromUser = byUser,
                toUser = game.creator,
                lobbyGame = game
            )
        )

        val notifications = listOf(notificationMapper.mapToStompDto(notification))

        eventPublisher.publishEvent(StompSendToUserEvent(game.creator.id.toString(), USER_NOTIFICATIONS, notifications))
    }

    @Transactional
    fun sendGameAccepted(byUser: User, game: LobbyGame) {
        val notification = notificationRepository.saveAndFlush(
            Notification(
                type = NotificationType.GAME_ACCEPTED,
                fromUser = byUser,
                toUser = game.creator,
                lobbyGame = game
            )
        )

        val notifications = listOf(notificationMapper.mapToStompDto(notification))

        eventPublisher.publishEvent(StompSendToUserEvent(game.creator.id.toString(), USER_NOTIFICATIONS, notifications))
    }

    @Transactional
    fun sendInviteToGame(toUser: User, game: LobbyGame) {
        val notification = notificationRepository.saveAndFlush(
            Notification(
                type = NotificationType.INVITE_TO_GAME,
                fromUser = game.creator,
                toUser = toUser,
                lobbyGame = game,
            )
        )

        val notifications = listOf(notificationMapper.mapToStompDto(notification))

        eventPublisher.publishEvent(StompSendToUserEvent(toUser.id.toString(), USER_NOTIFICATIONS, notifications))
    }

    companion object {
        private const val USER_NOTIFICATIONS = "/notifications"
    }
}
