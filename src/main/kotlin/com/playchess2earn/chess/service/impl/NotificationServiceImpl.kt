package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.dto.stomp.StompNotificationDto
import com.playchess2earn.chess.entity.LobbyGame
import com.playchess2earn.chess.entity.Notification
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.enums.NotificationType
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.mapper.NotificationMapper
import com.playchess2earn.chess.repository.NotificationRepository
import com.playchess2earn.chess.event.StompSendToUserEvent
import com.playchess2earn.chess.service.GameService
import com.playchess2earn.chess.service.LobbyService
import com.playchess2earn.chess.service.NotificationService
import com.playchess2earn.chess.service.UserService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class NotificationServiceImpl(
    private val gameService: GameService,
    private val lobbyService: LobbyService,
    private val notificationMapper: NotificationMapper,
    private val notificationRepository: NotificationRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val userService: UserService,
) : NotificationService {
    override fun getById(authentication: Authentication, id: Long): StompNotificationDto {
        val user = userService.getAuthenticatedUser(authentication)
        val notification = notificationRepository
            .findByIdAndToUserId(id, user.id!!)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        return notificationMapper.mapToStompDto(notification)
    }

    override fun getAllUnread(authentication: Authentication): List<StompNotificationDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return getAllUnread(user.id!!)
    }

    override fun getAllUnread(userId: Long): List<StompNotificationDto> =
        notificationRepository
            .findAllByToUserIdAndRead(userId, false)
            .map { notification ->
                notificationMapper.mapToStompDto(notification)
            }

    @Transactional
    override fun delete(authentication: Authentication, id: Long) {
        val user = userService.getAuthenticatedUser(authentication)
        val notification = notificationRepository
            .findByIdAndToUserId(id, user.id!!)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        notificationRepository.delete(notification)
    }

    @Transactional
    override fun deleteAll(authentication: Authentication) {
        val user = userService.getAuthenticatedUser(authentication)

        notificationRepository.deleteByToUserId(user.id!!)
    }

    @Transactional
    override fun accept(authentication: Authentication, id: Long) {
        val user = userService.getAuthenticatedUser(authentication)
        val notification = notificationRepository.findByIdAndToUserId(id, user.id!!)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        when (notification.type) {
            NotificationType.INVITE_TO_GAME -> {
                val game = notification.lobbyGame!!

                gameService.createGame(game)
                sendGameAccepted(game.creator, game)
            }

            else -> {}
        }

        notificationRepository.delete(notification)
    }

    @Transactional
    override fun decline(authentication: Authentication, id: Long) {
        val user = userService.getAuthenticatedUser(authentication)
        val notification = notificationRepository
            .findByIdAndToUserId(id, user.id!!)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        when (notification.type) {
            NotificationType.GAME_ACCEPTED,
            NotificationType.INVITE_TO_GAME -> {
                val game = notification.lobbyGame

                lobbyService.cancelGame(user, game!!.id)
            }
        }

        notificationRepository.delete(notification)
    }

    override fun sendAllUnread(userId: Long) {
        val notifications = getAllUnread(userId)

        eventPublisher.publishEvent(StompSendToUserEvent(userId.toString(), USER_NOTIFICATIONS, notifications))
    }

    @Transactional
    override fun sendGameAccepted(byUser: User, game: LobbyGame) {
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
    override fun sendInviteToGame(toUser: User, game: LobbyGame) {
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