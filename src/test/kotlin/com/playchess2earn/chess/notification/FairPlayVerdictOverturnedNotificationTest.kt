package com.playchess2earn.chess.notification

import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.FairPlayVerdictOverturnedEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import java.lang.reflect.InvocationTargetException
import java.math.BigDecimal
import java.util.Optional

/**
 * The player on the other side of an overturned fair-play verdict is told
 * (EG-571): the case is overturned, the game's result stands again, and a
 * refund the verdict paid them stays theirs.
 *
 * Through the real listener and the real delivery, as
 * [NotificationListenerRepeatTest] drives them.
 */
class FairPlayVerdictOverturnedNotificationTest {
    private val notificationRepository = mock(NotificationRepository::class.java)
    private val users = mock(UserRepository::class.java)
    private val deliveries = mock(NotificationDeliveries::class.java)
    private val rows = mutableListOf<Notification>()

    private val service = notifications()

    @BeforeEach
    fun stub() {
        given(deliveries.claim(anyString())).willReturn(true)
        given(notificationRepository.saveAndFlush(nn(any(Notification::class.java))))
            .willAnswer { it.getArgument<Notification>(0).also(rows::add) }
        given(users.findById(VICTIM.id!!)).willReturn(Optional.of(VICTIM))
    }

    @Test
    fun `the victim of an overturned verdict is told the case is overturned and that the refund stays theirs`() {
        service.onFairPlayVerdictOverturned(FairPlayVerdictOverturnedEvent(1531L, VICTIM.id!!, BigDecimal("10.50")))

        val row = rows.single()

        assertThat(row.toUser.id).isEqualTo(VICTIM.id)
        assertThat(row.type).isEqualTo(NotificationType.FAIRPLAY_VERDICT_OVERTURNED)
        assertThat(row.message)
            .contains("#1531")
            .contains("overturned on appeal")
            .contains("result stands again")
            .contains("\$10.50")
            .contains("stays yours")
    }

    @Test
    fun `an opponent the verdict refunded nothing is told of no money`() {
        service.onFairPlayVerdictOverturned(FairPlayVerdictOverturnedEvent(1531L, VICTIM.id!!, null))

        val row = rows.single()

        assertThat(row.message).contains("#1531").contains("overturned on appeal").doesNotContain("\$")
    }

    @Test
    fun `the notice opens the overturned case itself, filed and banded with the refund it is about`() {
        service.onFairPlayVerdictOverturned(FairPlayVerdictOverturnedEvent(1531L, VICTIM.id!!, BigDecimal("10.50")))

        val row = rows.single()

        // The tab was as far as this went until EG-673; the row has always
        // carried the case, and the archive has always been able to open it.
        assertThat(linkFor(row)).isEqualTo("/@me/tribunal?case=1531")
        assertThat(row.type.category).isEqualTo(NotificationCategory.DEPOSITS_WITHDRAWALS)
        assertThat(row.type.priority).isEqualTo(NotificationPriority.MONEY)
    }

    @Test
    fun `the same overturn heard twice is told once`() {
        val taken = mutableSetOf<String>()

        given(deliveries.claim(anyString())).willAnswer { taken.add(it.getArgument(0)) }

        repeat(2) {
            service.onFairPlayVerdictOverturned(FairPlayVerdictOverturnedEvent(1531L, VICTIM.id!!, BigDecimal("10.50")))
        }

        assertThat(rows).hasSize(1)
    }

    private fun notifications(): NotificationService {
        lateinit var real: NotificationService

        val self =
            mock(NotificationService::class.java) { call ->
                try {
                    call.method.invoke(real, *call.arguments)
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            }
        val mapper = mock(NotificationMapper::class.java)

        given(mapper.mapToStompDto(nn(any(Notification::class.java)))).willReturn(mock(StompNotificationDto::class.java))

        real =
            NotificationService(
                notificationMapper = mapper,
                notificationRepository = notificationRepository,
                eventPublisher = mock(ApplicationEventPublisher::class.java),
                userService = mock(UserService::class.java),
                userRepository = users,
                lobbyRepository = mock(LobbyRepository::class.java),
                gameRepository = mock(GameRepository::class.java),
                lobbyService = mock(LobbyService::class.java),
                friendService = mock(FriendService::class.java),
                userSettingsRepository = mock(UserSettingsRepository::class.java),
                pushService = mock(PushService::class.java),
                notificationDeliveries = deliveries,
                webClientBaseUrl = "https://web.test",
                self = self,
            )

        return real
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        val VICTIM = User(id = 7L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))
    }
}
