package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.event.TournamentStartingEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Optional

/**
 * "Remind me" on a tournament nobody made you enter.
 *
 * The nudge already went to entrants; the point of this is the other half of
 * the audience -- a watcher on the hub's quiet-hours schedule -- and that
 * adding them does not double up on anyone who is both.
 */
class TournamentReminderTest {
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val reminderRepository = mock(TournamentReminderRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val scheduled = tournament(TournamentStatus.SCHEDULED)
    private val funded = tournament(TournamentStatus.SCHEDULED).copy(prizeModel = TournamentPrizeModel.FUNDED, prizeFund = BigDecimal("250"))

    private fun service() =
        TournamentService(
            tournamentRepository,
            playerRepository,
            reminderRepository,
            mock(TournamentEntrantResolver::class.java),
            mock(MoneyService::class.java),
            mock(ResponsibleGuard::class.java),
            MoneyProperties(enforce = false),
            TournamentProperties(),
            mock(TournamentGuard::class.java),
            mock(TournamentSettlementService::class.java),
            mock(SponsorPort::class.java),
        )

    private fun lifecycle() =
        TournamentLifecycleService(
            tournamentRepository,
            playerRepository,
            reminderRepository,
            mock(TournamentPairingRepository::class.java),
            mock(TournamentResultService::class.java),
            mock(TournamentSettlementService::class.java),
            mock(TournamentGuard::class.java),
            TournamentProperties(),
            eventPublisher,
            mock(TournamentQueryService::class.java),
        )

    // ------------------------------------------------------------ subscribing

    @Test
    fun aWatcherCanAskToBeToldWithoutBuyingASeat() {
        given(tournamentRepository.findById(anyString())).willReturn(Optional.of(scheduled))

        service().remindMe(watcher(), scheduled.id)

        verify(reminderRepository).save(nn(any(TournamentReminder::class.java)))
        verify(playerRepository, never()).save(nn(any(TournamentPlayer::class.java)))
    }

    @Test
    fun askingTwiceIsStillOneReminder() {
        given(tournamentRepository.findById(anyString())).willReturn(Optional.of(scheduled))
        given(reminderRepository.existsByTournamentIdAndUserId(anyString(), anyLong())).willReturn(true)

        service().remindMe(watcher(), scheduled.id)

        // A double tap must not race the unique constraint into a 500.
        verify(reminderRepository, never()).save(nn(any(TournamentReminder::class.java)))
    }

    @Test
    fun thereIsNothingLeftToRemindYouOfOnceItHasStarted() {
        given(tournamentRepository.findById(anyString())).willReturn(
            Optional.of(tournament(TournamentStatus.RUNNING)),
        )

        assertThatThrownBy { service().remindMe(watcher(), scheduled.id) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("already started")
    }

    @Test
    fun droppingAReminderYouNeverSetIsNotAnError() {
        given(tournamentRepository.findById(anyString())).willReturn(Optional.of(scheduled))

        service().forgetMe(watcher(), scheduled.id)

        verify(reminderRepository).deleteByTournamentIdAndUserId(scheduled.id, WATCHER_ID)
    }

    // ------------------------------------------------------------- the fan-out

    @Test
    fun theNudgeReachesEntrantsAndWatchersAlike() {
        given(playerRepository.findAllByTournamentId(anyString()))
            .willReturn(listOf(seat(ENTRANT_ID)))
        given(reminderRepository.subscriberIds(anyString())).willReturn(listOf(WATCHER_ID))

        lifecycle().remindStartingSoon(scheduled, Instant.now())

        assertThat(published().userIds).containsExactlyInAnyOrder(ENTRANT_ID, WATCHER_ID)
    }

    @Test
    fun anEntrantWhoAlsoSetAReminderIsToldOnce() {
        given(playerRepository.findAllByTournamentId(anyString()))
            .willReturn(listOf(seat(ENTRANT_ID)))
        given(reminderRepository.subscriberIds(anyString())).willReturn(listOf(ENTRANT_ID))

        lifecycle().remindStartingSoon(scheduled, Instant.now())

        assertThat(published().userIds).containsExactly(ENTRANT_ID)
    }

    @Test
    fun `the nudge carries the start time and the prize fund, so the row can count down to the start and name what is at stake`() {
        given(playerRepository.findAllByTournamentId(anyString()))
            .willReturn(listOf(seat(ENTRANT_ID)))
        given(reminderRepository.subscriberIds(anyString())).willReturn(emptyList())

        lifecycle().remindStartingSoon(funded, Instant.now())

        assertThat(published().startsAt).isEqualTo(funded.startsAt.toEpochMilli())
        assertThat(published().prizeFund).isEqualByComparingTo("250")
    }

    @Test
    fun nobodyWaitingMeansNothingSent() {
        given(playerRepository.findAllByTournamentId(anyString())).willReturn(emptyList())
        given(reminderRepository.subscriberIds(anyString())).willReturn(emptyList())

        lifecycle().remindStartingSoon(scheduled, Instant.now())

        // Still stamped, so the row is not reconsidered every minute until it starts.
        verify(tournamentRepository).save(nn(any(Tournament::class.java)))
        verify(eventPublisher, never()).publishEvent(nn(any(TournamentStartingEvent::class.java)))
    }

    // ---------------------------------------------------------------- fixtures

    private fun published(): TournamentStartingEvent {
        val captor = ArgumentCaptor.forClass(TournamentStartingEvent::class.java)

        verify(eventPublisher).publishEvent(nn(captor.capture()))

        return captor.value
    }

    private fun tournament(status: TournamentStatus): Tournament {
        val now = Instant.now()

        return Tournament(
            id = "tourney000001",
            name = "Friday Night Blitz",
            slug = "fnb9xk2",
            status = status,
            organizer = user(1L, "organizer"),
            startsAt = now.plus(Duration.ofMinutes(10)),
            endsAt = now.plus(Duration.ofMinutes(70)),
            durationMins = 60,
            entryFee = BigDecimal.ZERO,
        )
    }

    private fun seat(userId: Long) =
        TournamentPlayer(
            id = userId,
            tournament = scheduled,
            user = user(userId, "entrant"),
        )

    private fun watcher() = user(WATCHER_ID, "watcher")

    private fun user(id: Long, nickname: String) =
        User(
            id = id,
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    private companion object {
        const val ENTRANT_ID = 7L
        const val WATCHER_ID = 42L
    }
}
