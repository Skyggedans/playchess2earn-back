package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Optional

/**
 * What a tournament's money writers decide from: the row as read under its lock
 * ([TournamentRowLock.findByIdForUpdate]), never an earlier read (EG-625).
 *
 * Each case gives the plain read the scheduled event a racing request would
 * have seen, and the locked read what had been committed by the time the lock
 * was granted. The decision must follow the locked read, before any money
 * moves: a withdrawal that acts on the stale read gives back an entry fee the
 * cancellation is refunding at the same moment. The race itself, on Postgres,
 * is [TournamentLeaveCancelRaceTest].
 */
class TournamentServiceRowLockTest {
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val settlementService = mock(TournamentSettlementService::class.java)

    private val service =
        TournamentService(
            tournamentRepository = tournamentRepository,
            tournamentPlayerRepository = playerRepository,
            tournamentReminderRepository = mock(TournamentReminderRepository::class.java),
            tournamentEntrantResolver = mock(TournamentEntrantResolver::class.java),
            moneyService = moneyService,
            responsibleGuard = mock(ResponsibleGuard::class.java),
            moneyProperties = MoneyProperties(enforce = true),
            properties = TournamentProperties(paidEnabled = true),
            guard = mock(TournamentGuard::class.java),
            settlementService = settlementService,
            sponsorPort = mock(SponsorPort::class.java),
        )

    private val organizer = User(id = 1L, email = "organizer@example.com", nickname = "organizer", roles = listOf(UserRole.USER))
    private val player = User(id = 7L, email = "player@example.com", nickname = "player", roles = listOf(UserRole.USER))

    @Test
    fun `a leave that finds the event cancelled under the lock refunds nothing`() {
        givenCanceledMeanwhile()

        assertRefused("Tournament is over") { service.leave(player, EVENT_ID) }

        verify(playerRepository, never()).delete(nn(any(TournamentPlayer::class.java)))
    }

    @Test
    fun `a leave of an event still scheduled under the lock gives the entry fee back`() {
        val event = event(TournamentStatus.SCHEDULED)

        given(tournamentRepository.findById(EVENT_ID)).willReturn(Optional.of(event))
        given(tournamentRepository.findByIdForUpdate(EVENT_ID)).willReturn(event)
        given(playerRepository.findByTournamentIdAndUserId(nn(anyString()), anyLong())).willReturn(entry(event))

        service.leave(player, EVENT_ID)

        verify(playerRepository).delete(nn(any(TournamentPlayer::class.java)))
        verify(moneyService).releasePartOfReserve(player.id!!, MoneyService.REF_TOURNAMENT, EVENT_ID, FEE)
    }

    @Test
    fun `a cancel that finds the event already cancelled under the lock settles nothing`() {
        givenCanceledMeanwhile()

        assertRefused("cannot be canceled") { service.cancel(organizer, EVENT_ID) }

        verifyNoInteractions(settlementService)
        verify(tournamentRepository, never()).save(nn(any(Tournament::class.java)))
    }

    /** Scheduled when read, pulled by the time the lock was granted. */
    private fun givenCanceledMeanwhile() {
        given(tournamentRepository.findById(EVENT_ID)).willReturn(Optional.of(event(TournamentStatus.SCHEDULED)))
        given(tournamentRepository.findByIdForUpdate(EVENT_ID)).willReturn(event(TournamentStatus.CANCELED))
        given(playerRepository.findByTournamentIdAndUserId(nn(anyString()), anyLong()))
            .willReturn(entry(event(TournamentStatus.CANCELED)))
    }

    private fun assertRefused(
        message: String,
        block: () -> Unit,
    ) {
        assertThatThrownBy { block() }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining(message)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.CONFLICT)

        verifyNoInteractions(moneyService)
    }

    private fun event(status: TournamentStatus) =
        Tournament(
            id = EVENT_ID,
            name = "EG625 Blitz",
            slug = "eg625blitz",
            status = status,
            organizer = organizer,
            startsAt = Instant.now().plus(Duration.ofHours(1)),
            endsAt = Instant.now().plus(Duration.ofHours(2)),
            durationMins = 60,
            prizeModel = TournamentPrizeModel.PAID_ENTRY,
            entryFee = FEE,
        )

    private fun entry(event: Tournament) =
        TournamentPlayer(
            tournament = event,
            user = player,
            seedRating = 1500,
            entryPaid = FEE,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val EVENT_ID = "tourney625001"

        val FEE = BigDecimal("10.00")
    }
}
