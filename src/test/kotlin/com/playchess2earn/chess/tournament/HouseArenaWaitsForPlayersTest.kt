package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.event.TournamentCompletedEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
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
 * A house arena waits for its players (EG-739).
 *
 * The first hourly arena on the stand was cancelled at its start because nobody
 * had registered, and with few people about that is what nearly every one of
 * them would do. The rule the lobby already follows applies: somebody must be
 * able to wait for an opponent. So the platform's own arena starts with whoever
 * is there, stays open to late entries, and only an arena nobody played a game
 * in is taken off the schedule — at its end, not at its start. A player's own
 * tournament keeps the two-player rule, which is what returns its entry fees.
 */
class HouseArenaWaitsForPlayersTest {
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val guard = mock(TournamentGuard::class.java)

    private val lifecycle =
        TournamentLifecycleService(
            tournamentRepository,
            playerRepository,
            mock(TournamentReminderRepository::class.java),
            mock(TournamentPairingRepository::class.java),
            mock(TournamentResultService::class.java),
            mock(TournamentSettlementService::class.java),
            guard,
            TournamentProperties(),
            eventPublisher,
            mock(TournamentQueryService::class.java),
        )

    @Test
    fun `a house arena nobody has entered starts all the same`() {
        val due = arena(TournamentStatus.SCHEDULED, TournamentSource.PLATFORM)

        given(tournamentRepository.findById(ID)).willReturn(Optional.of(due))
        given(playerRepository.countByTournamentId(ID)).willReturn(0)
        given(tournamentRepository.transition(ID, TournamentStatus.SCHEDULED, TournamentStatus.RUNNING)).willReturn(1)
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        lifecycle.start(ID)

        verify(tournamentRepository).transition(ID, TournamentStatus.SCHEDULED, TournamentStatus.RUNNING)
        verify(tournamentRepository, never()).transition(ID, TournamentStatus.SCHEDULED, TournamentStatus.CANCELED)
        assertThat(savedStatus()).isEqualTo(TournamentStatus.RUNNING)
    }

    @Test
    fun `a player's own tournament with one entrant is still cancelled at its start`() {
        val due = arena(TournamentStatus.SCHEDULED, TournamentSource.COMMUNITY)

        given(tournamentRepository.findById(ID)).willReturn(Optional.of(due))
        given(playerRepository.countByTournamentId(ID)).willReturn(1)
        given(tournamentRepository.transition(ID, TournamentStatus.SCHEDULED, TournamentStatus.CANCELED)).willReturn(1)
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        lifecycle.start(ID)

        verify(tournamentRepository, never()).transition(ID, TournamentStatus.SCHEDULED, TournamentStatus.RUNNING)
        assertThat(savedStatus()).isEqualTo(TournamentStatus.CANCELED)
    }

    @Test
    fun `a house arena that ends without a game played leaves the schedule as cancelled`() {
        val over = arena(TournamentStatus.FINISHING, TournamentSource.PLATFORM)

        given(tournamentRepository.tryLockArena(ID)).willReturn(true)
        given(tournamentRepository.findById(ID)).willReturn(Optional.of(over))
        given(tournamentRepository.transition(ID, TournamentStatus.FINISHING, TournamentStatus.CANCELED)).willReturn(1)
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        // One player sat the whole arena out and nobody came.
        given(playerRepository.findAllByTournamentId(ID))
            .willReturn(listOf(TournamentPlayer(id = 1, tournament = over, user = user(7), gamesPlayed = 0)))

        lifecycle.finish(ID)

        verify(tournamentRepository, never()).transition(ID, TournamentStatus.FINISHING, TournamentStatus.COMPLETED)
        assertThat(savedStatus()).isEqualTo(TournamentStatus.CANCELED)
        // Nothing was played, so nobody finished anything.
        verify(eventPublisher, never()).publishEvent(nn(any(TournamentCompletedEvent::class.java)))
    }

    @Test
    fun `a house arena somebody played in completes as any other`() {
        val over = arena(TournamentStatus.FINISHING, TournamentSource.PLATFORM)

        given(tournamentRepository.tryLockArena(ID)).willReturn(true)
        given(tournamentRepository.findById(ID)).willReturn(Optional.of(over))
        given(tournamentRepository.transition(ID, TournamentStatus.FINISHING, TournamentStatus.COMPLETED)).willReturn(1)
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(playerRepository.findAllByTournamentId(ID))
            .willReturn(listOf(TournamentPlayer(id = 1, tournament = over, user = user(7), gamesPlayed = 2)))

        lifecycle.finish(ID)

        assertThat(savedStatus()).isEqualTo(TournamentStatus.COMPLETED)
    }

    private fun savedStatus(): TournamentStatus {
        val saved = ArgumentCaptor.forClass(Tournament::class.java)

        verify(tournamentRepository).save(nn(saved.capture()))

        return saved.value.status
    }

    private fun arena(
        status: TournamentStatus,
        source: TournamentSource,
    ): Tournament {
        val now = Instant.now()

        return Tournament(
            id = ID,
            name = "Hourly Blitz Arena",
            slug = "hba9xk2",
            status = status,
            source = source,
            organizer = user(1),
            startsAt = now.minus(Duration.ofMinutes(if (status == TournamentStatus.SCHEDULED) 1 else 50)),
            endsAt = now.plus(Duration.ofMinutes(if (status == TournamentStatus.SCHEDULED) 44 else -5)),
            durationMins = 45,
            entryFee = BigDecimal.ZERO,
        )
    }

    private fun user(id: Long) =
        User(
            id = id,
            email = "u$id@example.com",
            nickname = "u$id",
            roles = listOf(UserRole.USER),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val ID = "tourney000001"
    }
}
