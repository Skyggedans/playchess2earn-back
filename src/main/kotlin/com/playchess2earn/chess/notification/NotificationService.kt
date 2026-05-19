package com.playchess2earn.chess.notification

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.notification.dto.StompNotificationDto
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
                val game = notification.lobbyGame!!

                eventPublisher.publishEvent(NotificationInviteAcceptedEvent(game.id))
                self.sendGameAccepted(game.creator, game)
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

        self.sendGameAccepted(byUser, game)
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
