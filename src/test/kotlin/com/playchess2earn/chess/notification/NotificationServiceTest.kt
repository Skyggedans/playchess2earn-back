package com.playchess2earn.chess.notification

import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher

/**
 * Verifies the per-category gate in [NotificationService.deliverInApp], driven
 * through `sendFriendshipRequest` (a `FRIENDS_SOCIAL` type). Push governs the
 * in-app notification as a whole; email is independent.
 */
class NotificationServiceTest {

    private val notificationMapper = mock(NotificationMapper::class.java)
    private val notificationRepository = mock(NotificationRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val userSettingsRepository = mock(UserSettingsRepository::class.java)
    private val pushService = mock(PushService::class.java)

    private val service = NotificationService(
        notificationMapper = notificationMapper,
        notificationRepository = notificationRepository,
        eventPublisher = eventPublisher,
        userService = mock(UserService::class.java),
        userRepository = mock(UserRepository::class.java),
        lobbyRepository = mock(LobbyRepository::class.java),
        lobbyService = mock(LobbyService::class.java),
        friendService = mock(FriendService::class.java),
        userSettingsRepository = userSettingsRepository,
        pushService = pushService,
        webClientBaseUrl = "https://web.test",
        self = mock(NotificationService::class.java),
    )

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long, nickname: String) =
        User(id = id, email = "$nickname@test", nickname = nickname, roles = emptyList())

    private fun friendsSocial(userId: Long, push: Boolean, email: Boolean) =
        UserSettings(userId = userId, notifyFriendsSocialPush = push, notifyFriendsSocialEmail = email)

    private fun publishedEvents(): List<Any> {
        val captor = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, atLeastOnce()).publishEvent(nn(captor.capture()))

        return captor.allValues
    }

    @BeforeEach
    fun stubPersistenceAndMapping() {
        given(notificationRepository.saveAndFlush(nn(any(Notification::class.java))))
            .willAnswer { it.getArgument(0) }
        given(notificationMapper.mapToStompDto(nn(any(Notification::class.java))))
            .willReturn(mock(StompNotificationDto::class.java))
    }

    @Test
    fun `push on persists, pushes over STOMP and to devices, and sends no email`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(friendsSocial(7, push = true, email = false))

        service.sendFriendshipRequest(user(3, "alice"), user(7, "bob"))

        verify(notificationRepository).saveAndFlush(nn(any(Notification::class.java)))
        verify(pushService).sendToUser(eq(7L), nn(any(StompNotificationDto::class.java)), anyString(), anyString())

        val events = publishedEvents()

        assertThat(events).anyMatch { it is StompSendToUserEvent }
        assertThat(events).noneMatch { it is SendEmailEvent }
    }

    @Test
    fun `push off suppresses the in-app notification entirely`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(friendsSocial(7, push = false, email = false))

        service.sendFriendshipRequest(user(3, "alice"), user(7, "bob"))

        verify(notificationRepository, never()).saveAndFlush(nn(any(Notification::class.java)))
        verify(eventPublisher, never()).publishEvent(nn(any()))
        verifyNoInteractions(pushService)
    }

    @Test
    fun `email on sends an email independently of a muted push channel`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(friendsSocial(7, push = false, email = true))

        service.sendFriendshipRequest(user(3, "alice"), user(7, "bob"))

        // Push muted: no persistence, no STOMP, no device push...
        verify(notificationRepository, never()).saveAndFlush(nn(any(Notification::class.java)))
        verifyNoInteractions(pushService)

        // ...but the email still goes out.
        val events = publishedEvents()

        assertThat(events).anyMatch { it is SendEmailEvent }
        assertThat(events).noneMatch { it is StompSendToUserEvent }
    }
}
