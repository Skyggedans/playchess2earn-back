package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.notification.LiveNotifications
import com.playchess2earn.chess.shared.event.InMemoryOutbox
import com.playchess2earn.chess.shared.event.NoTransactions
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.util.Date
import java.util.Optional
import java.util.concurrent.TimeUnit

/**
 * A limit raise that has landed, and a timeout that has run out, are
 * announced as the schedule records them (EG-547).
 *
 * [ResponsibleSchedule] published both notices after the service's
 * transaction had committed. Their listeners are module listeners, which
 * Spring skips while no transaction runs, and Modulith stores the publication
 * all the same: the player heard only when the resubmission job (EG-510)
 * picked the row up, five minutes or more later -- and a replica that stopped
 * between the commit and the publish never told them at all.
 *
 * Driven through Modulith's own multicaster and registry into the real
 * listeners ([LiveNotifications]); the services sit behind Spring's
 * transaction proxy, so their own annotations open the transactions.
 */
class ResponsibleNoticesLiveTest {
    private val notifications = LiveNotifications()
    private val changes = FakeResponsibleLimitChangeRepository()
    private val breaks = FakeResponsibleBreakRepository()

    @BeforeEach
    fun stub() {
        given(notifications.users.findById(PLAYER.id!!)).willReturn(Optional.of(PLAYER))
    }

    @Test
    fun `a limit raise is announced as the schedule applies it`() {
        changes.save(
            ResponsibleLimitChange(
                userId = PLAYER.id!!,
                field = ResponsibleLimitField.DEPOSIT_DAILY,
                fromUsd = BigDecimal("250"),
                toUsd = BigDecimal("1000"),
                requestedAt = ago(hours = 25),
                effectiveAt = ago(hours = 1),
            ),
        )

        notifications.runner.run { context ->
            scheduleOver(context).announce()

            verify(notifications.self).deliverResponsibleLimitRaised(PLAYER, "DEPOSIT_DAILY", BigDecimal("1000"))
            assertThat(context.getBean(InMemoryOutbox::class.java).findIncompletePublications())
                .`as`("publications left for the resubmission job")
                .isEmpty()
        }
    }

    @Test
    fun `a timeout that has run out is announced as the schedule marks it`() {
        breaks.save(
            ResponsibleBreak(
                userId = PLAYER.id!!,
                kind = ResponsibleBreakKind.TIMEOUT,
                startedAt = ago(hours = 8 * 24),
                endsAt = ago(hours = 24),
            ),
        )

        notifications.runner.run { context ->
            scheduleOver(context).announce()

            verify(notifications.self).deliverResponsibleBreakEnded(PLAYER)
            assertThat(context.getBean(InMemoryOutbox::class.java).findIncompletePublications())
                .`as`("publications left for the resubmission job")
                .isEmpty()
        }
    }

    private fun scheduleOver(events: ApplicationEventPublisher): ResponsibleSchedule {
        val properties = ResponsibleProperties()

        return ResponsibleSchedule(
            responsibleLimitsService =
                transactional(ResponsibleLimitsService(FakeResponsibleLimitsRepository(), changes, properties), NoTransactions()),
            responsibleBreakService = transactional(ResponsibleBreakService(breaks, properties, events), NoTransactions()),
            responsibleLimitChangeRepository = changes,
            eventPublisher = events,
        )
    }

    private fun ago(hours: Long) = Date(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(hours))

    private companion object {
        val PLAYER = User(id = 7L, email = "player@example.com", nickname = "player", roles = listOf(UserRole.USER))
    }
}
