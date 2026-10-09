package com.playchess2earn.chess.notification

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.notification.push.DevicePlatform
import com.playchess2earn.chess.notification.push.DeviceToken
import com.playchess2earn.chess.notification.push.DeviceTokenRepository
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.FriendshipRequestedEvent
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.lang.reflect.InvocationTargetException
import java.time.Clock
import java.util.Optional

/**
 * A notification listener that runs twice for one event delivers once (EG-544).
 *
 * Modulith marks a publication complete only after the listener's transaction
 * has committed, in a transaction of its own, so a replica that stops in
 * between leaves the publication to EG-510's job, which runs the listener
 * again five minutes or more later. Every one of the 25 notification
 * listeners then delivered again: a second bell row, a second e-mail -- sent
 * even when no row is kept, with pushes off -- and a second device push. The
 * push was worse still: an HTTP call made inside the listener's transaction,
 * so a listener that failed after it rolled the row back but not the push,
 * and its retry pushed again.
 *
 * Against Postgres, because the check is SQL: `notification_deliveries` as
 * V132 makes it, written in the listener's own transaction (a real one, from
 * the slice's transaction manager). The pushes are counted by a fake gorush
 * the real [PushService] posts to; the bell rows and e-mails by the mocks they
 * go through.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class NotificationDeliveryRepeatTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    private val gorush = FakeGorush()
    private val notificationRepository = mock(NotificationRepository::class.java)
    private val notificationMapper = mock(NotificationMapper::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val users = mock(UserRepository::class.java)
    private val settings = mock(UserSettingsRepository::class.java)
    private val devices = mock(DeviceTokenRepository::class.java)

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(NotificationService::class.java) as Logger

    private lateinit var deliveries: NotificationDeliveries
    private lateinit var service: NotificationService

    @BeforeEach
    fun setUp() {
        ResourceDatabasePopulator(ClassPathResource("db/migration/V132__notification_deliveries.sql")).execute(jdbc.dataSource!!)
        jdbc.update("delete from notification_deliveries")

        given(users.findById(ALICE.id!!)).willReturn(Optional.of(ALICE))
        given(users.findById(BOB.id!!)).willReturn(Optional.of(BOB))
        given(notificationRepository.saveAndFlush(nn(any(Notification::class.java)))).willAnswer { it.getArgument(0) }
        given(notificationMapper.mapToStompDto(nn(any(Notification::class.java)))).willReturn(mock(StompNotificationDto::class.java))
        given(
            devices.findByUserId(BOB.id!!),
        ).willReturn(listOf(DeviceToken(userId = BOB.id!!, token = "t", platform = DevicePlatform.ANDROID)))
        bobWants(push = true, email = true)

        deliveries = NotificationDeliveries(NamedParameterJdbcTemplate(jdbc))
        service = notifications()

        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
        gorush.close()
    }

    @Test
    fun `a friend request heard twice is one bell row, one e-mail and one push`() {
        val requested = FriendshipRequestedEvent(requesterId = ALICE.id!!, addresseeId = BOB.id!!, friendshipId = 41)

        asListener { service.onFriendshipRequested(requested) }
        asListener { service.onFriendshipRequested(requested) }

        assertThat(rows()).isEqualTo(1)
        assertThat(emails()).isEqualTo(1)
        assertThat(gorush.pushes).isEqualTo(1)
    }

    @Test
    fun `a new request after a decline is a new notification`() {
        asListener { service.onFriendshipRequested(FriendshipRequestedEvent(ALICE.id!!, BOB.id!!, friendshipId = 41)) }
        asListener { service.onFriendshipRequested(FriendshipRequestedEvent(ALICE.id!!, BOB.id!!, friendshipId = 42)) }

        assertThat(rows()).isEqualTo(2)
        assertThat(emails()).isEqualTo(2)
        assertThat(gorush.pushes).isEqualTo(2)
    }

    @Test
    fun `a listener that fails after delivering has pushed nothing, and its retry pushes once`() {
        val requested = FriendshipRequestedEvent(ALICE.id!!, BOB.id!!, friendshipId = 41)

        assertThatThrownBy {
            asListener {
                service.onFriendshipRequested(requested)
                // Whatever fails after the delivery rolls the listener back.
                throw IllegalStateException("the listener failed after delivering")
            }
        }.isInstanceOf(IllegalStateException::class.java)
        assertThat(gorush.pushes).`as`("pushes from a listener that rolled back").isZero()

        asListener { service.onFriendshipRequested(requested) }

        assertThat(gorush.pushes).isEqualTo(1)
    }

    @Test
    fun `with pushes off, a notice heard twice is e-mailed once`() {
        bobWants(push = false, email = true)
        val requested = FriendshipRequestedEvent(ALICE.id!!, BOB.id!!, friendshipId = 41)

        asListener { service.onFriendshipRequested(requested) }
        asListener { service.onFriendshipRequested(requested) }

        assertThat(rows()).isZero()
        assertThat(gorush.pushes).isZero()
        assertThat(emails()).isEqualTo(1)
    }

    @Test
    fun `a publication stored before ids were carried is delivered each time it comes, with a WARN`() {
        // Nothing in it tells a repeat from the next request: a key made of
        // the two users would swallow a new request after a decline.
        val stored = FriendshipRequestedEvent(ALICE.id!!, BOB.id!!)

        asListener { service.onFriendshipRequested(stored) }
        asListener { service.onFriendshipRequested(stored) }

        assertThat(rows()).isEqualTo(2)
        assertThat(warnings()).hasSize(2).allSatisfy { assertThat(it).contains("FRIENDSHIP_REQUESTED").contains("repeat check") }
    }

    @Test
    fun `deliveries older than a day are forgotten, younger ones kept`() {
        jdbc.update("insert into notification_deliveries (dedup_key, created_at) values ('old', now() - interval '25 hours')")
        jdbc.update("insert into notification_deliveries (dedup_key, created_at) values ('young', now() - interval '23 hours')")

        NotificationDeliveryPrune(deliveries, Clock.systemUTC()).prune()

        assertThat(jdbc.queryForList("select dedup_key from notification_deliveries", String::class.java)).containsExactly("young")
    }

    private fun bobWants(
        push: Boolean,
        email: Boolean,
    ) {
        given(settings.findByUserId(BOB.id!!))
            .willReturn(UserSettings(userId = BOB.id!!, notifyFriendsSocialPush = push, notifyFriendsSocialEmail = email))
    }

    /** The listener's own transaction: `@ApplicationModuleListener` is `REQUIRES_NEW`. */
    private fun asListener(block: () -> Unit) =
        TransactionTemplate(transactionManager)
            .apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }
            .executeWithoutResult { block() }

    private fun rows() = mockingDetails(notificationRepository).invocations.count { it.method.name == "saveAndFlush" }

    private fun emails() = mockingDetails(eventPublisher).invocations.count { it.arguments.firstOrNull() is SendEmailEvent }

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    /** The service with `self` as itself: the listener's transaction is [asListener]'s. */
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
        val objectMapper = mock(ObjectMapper::class.java)

        given(objectMapper.writeValueAsString(any())).willReturn("{}")

        real =
            NotificationService(
                notificationMapper = notificationMapper,
                notificationRepository = notificationRepository,
                eventPublisher = eventPublisher,
                userService = mock(UserService::class.java),
                userRepository = users,
                lobbyRepository = mock(LobbyRepository::class.java),
                gameRepository = mock(GameRepository::class.java),
                lobbyService = mock(LobbyService::class.java),
                friendService = mock(FriendService::class.java),
                userSettingsRepository = settings,
                pushService = PushService(devices, objectMapper, gorush.url),
                notificationDeliveries = deliveries,
                webClientBaseUrl = "https://web.test",
                self = self,
            )

        return real
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        val ALICE = User(id = 3L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        val BOB = User(id = 7L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))
    }
}
