package com.playchess2earn.chess.notification

import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher

/**
 * Taking a notification back from an open page (EG-736).
 *
 * The server has always deleted an invite once its challenge was withdrawn or
 * answered elsewhere, and a friend request once it was answered elsewhere —
 * and told nobody. A page left open went on showing the row, with an Accept
 * that could only fail, until it was reloaded. The removal is now said on the
 * owner's own `/notifications/removed` topic, by id.
 */
class NotificationRetractionTest {
    private val notificationRepository = mock(NotificationRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private val service =
        NotificationService(
            notificationMapper = mock(NotificationMapper::class.java),
            notificationRepository = notificationRepository,
            eventPublisher = eventPublisher,
            userService = mock(UserService::class.java),
            userRepository = mock(UserRepository::class.java),
            lobbyRepository = mock(LobbyRepository::class.java),
            gameRepository = mock(GameRepository::class.java),
            lobbyService = mock(LobbyService::class.java),
            friendService = mock(FriendService::class.java),
            userSettingsRepository = mock(UserSettingsRepository::class.java),
            pushService = mock(PushService::class.java),
            notificationDeliveries = mock(NotificationDeliveries::class.java),
            webClientBaseUrl = "https://web.test",
            self = mock(NotificationService::class.java),
        )

    private val invited = User(id = 7L, email = "w@example.com", nickname = "white", roles = listOf(UserRole.USER))
    private val challenger = User(id = 8L, email = "b@example.com", nickname = "black", roles = listOf(UserRole.USER))

    private fun invite(id: Long) =
        Notification(id = id, type = NotificationType.INVITE_TO_GAME, fromUser = challenger, toUser = invited)

    @Test
    fun `a withdrawn challenge takes its invite off the invited player's open page`() {
        val row = invite(41L)

        given(notificationRepository.findAllByLobbyGameIdAndType("g1", NotificationType.INVITE_TO_GAME))
            .willReturn(listOf(row))

        service.deleteInviteNotifications("g1")

        verify(notificationRepository).delete(row)
        verify(eventPublisher).publishEvent(StompSendToUserEvent("7", "/notifications/removed", listOf(41L)))
    }

    @Test
    fun `nothing to delete says nothing`() {
        given(notificationRepository.findAllByLobbyGameIdAndType("g1", NotificationType.INVITE_TO_GAME))
            .willReturn(emptyList())

        service.deleteInviteNotifications("g1")

        verify(eventPublisher, never()).publishEvent(org.mockito.ArgumentMatchers.any(StompSendToUserEvent::class.java))
    }
}
