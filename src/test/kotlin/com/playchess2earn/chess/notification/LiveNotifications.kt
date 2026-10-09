package com.playchess2earn.chess.notification

import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.InMemoryOutbox
import com.playchess2earn.chess.shared.event.NoTransactions
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.modulith.events.config.EnablePersistentDomainEvents
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement

/**
 * The real [NotificationService] as a bean behind Modulith's own multicaster
 * and registry, over an outbox in memory: its module listeners hear an event
 * exactly when production's would. No `@EnableAsync`, so a listener runs on
 * the publishing thread once the publisher's transaction commits, and has run
 * by the time the publisher returns.
 *
 * Its collaborators are mocks; [self] stands for the delivering half, so a
 * listener that ran is seen in what it asked [self] to deliver.
 */
class LiveNotifications {
    val self: NotificationService = mock(NotificationService::class.java)
    val users: UserRepository = mock(UserRepository::class.java)
    val lobbies: LobbyRepository = mock(LobbyRepository::class.java)
    val games: GameRepository = mock(GameRepository::class.java)

    /** Every delivery its own: the repeat check is EG-544's tests' business, not these. */
    val deliveries: NotificationDeliveries =
        mock(NotificationDeliveries::class.java).also { given(it.claim(anyString())).willReturn(true) }

    val runner: ApplicationContextRunner =
        ApplicationContextRunner()
            .withUserConfiguration(Outbox::class.java)
            .withBean(NotificationService::class.java, {
                NotificationService(
                    notificationMapper = mock(NotificationMapper::class.java),
                    notificationRepository = mock(NotificationRepository::class.java),
                    eventPublisher = mock(ApplicationEventPublisher::class.java),
                    userService = mock(UserService::class.java),
                    userRepository = users,
                    lobbyRepository = lobbies,
                    gameRepository = games,
                    lobbyService = mock(LobbyService::class.java),
                    friendService = mock(FriendService::class.java),
                    userSettingsRepository = mock(UserSettingsRepository::class.java),
                    pushService = mock(PushService::class.java),
                    notificationDeliveries = deliveries,
                    webClientBaseUrl = "https://web.test",
                    self = self,
                )
            })

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnablePersistentDomainEvents
    class Outbox {
        @Bean
        fun eventPublicationRepository() = InMemoryOutbox()

        @Bean
        fun transactionManager(): PlatformTransactionManager = NoTransactions()
    }
}
