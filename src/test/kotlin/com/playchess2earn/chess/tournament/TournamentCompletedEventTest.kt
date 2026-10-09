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
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Optional

/**
 * "This arena is over", as the sponsor module hears it.
 *
 * A per-day mission keys its period by the event's `occurredAt`, not by when
 * the event is delivered, which can be after midnight (EG-545). So the event
 * has to carry the moment the tournament completed: the same `finishedAt` the
 * completion writes.
 */
class TournamentCompletedEventTest {
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private val lifecycle =
        TournamentLifecycleService(
            tournamentRepository,
            playerRepository,
            mock(TournamentReminderRepository::class.java),
            mock(TournamentPairingRepository::class.java),
            mock(TournamentResultService::class.java),
            mock(TournamentSettlementService::class.java),
            mock(TournamentGuard::class.java),
            TournamentProperties(),
            eventPublisher,
            mock(TournamentQueryService::class.java),
        )

    @Test
    fun `the completion is published with the moment it was written`() {
        val finishing = finishingTournament()

        given(tournamentRepository.tryLockArena(ID)).willReturn(true)
        given(tournamentRepository.findById(ID)).willReturn(Optional.of(finishing))
        given(tournamentRepository.transition(ID, TournamentStatus.FINISHING, TournamentStatus.COMPLETED))
            .willReturn(1)
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(playerRepository.findAllByTournamentId(ID))
            .willReturn(listOf(TournamentPlayer(id = 1, tournament = finishing, user = user(7), gamesPlayed = 3)))

        lifecycle.finish(ID)

        val saved = ArgumentCaptor.forClass(Tournament::class.java)
        val event = ArgumentCaptor.forClass(TournamentCompletedEvent::class.java)

        verify(tournamentRepository).save(nn(saved.capture()))
        verify(eventPublisher).publishEvent(nn(event.capture()))

        assertThat(event.value.finishers).containsEntry(7L, 3)
        assertThat(event.value.occurredAt).isEqualTo(saved.value.finishedAt!!.toEpochMilli())
    }

    private fun finishingTournament(): Tournament {
        val now = Instant.now()

        return Tournament(
            id = ID,
            name = "Friday Night Blitz",
            slug = "fnb9xk2",
            status = TournamentStatus.FINISHING,
            organizer = user(1),
            startsAt = now.minus(Duration.ofMinutes(70)),
            endsAt = now.minus(Duration.ofMinutes(10)),
            durationMins = 60,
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
