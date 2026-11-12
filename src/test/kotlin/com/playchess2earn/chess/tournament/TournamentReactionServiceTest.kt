package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Optional

/**
 * A reaction to a running arena (EG-742).
 *
 * Somebody watching could do nothing short of typing in the chat. A reaction
 * is fanned out to everyone on the arena's page and kept nowhere: it names
 * nobody, so it may travel on the public topic, and it is worth nothing a
 * minute later, so there is no row to store.
 */
class TournamentReactionServiceTest {
    private val tournaments = mock(TournamentRepository::class.java)
    private val limiter = mock(TournamentReactionLimiter::class.java)
    private val events = mock(ApplicationEventPublisher::class.java)

    private val service = TournamentReactionService(tournaments, limiter, events)

    @Test
    fun `a reaction to a running arena goes to everyone watching it, with nobody's name`() {
        given(tournaments.findById(ID)).willReturn(Optional.of(arena(TournamentStatus.RUNNING)))
        given(limiter.allows(7L)).willReturn(true)

        assertThat(service.react(7L, ID, TournamentReactionKind.FIRE)).isTrue()

        val sent = ArgumentCaptor.forClass(StompSendEvent::class.java)

        verify(events).publishEvent(nn(sent.capture()))

        assertThat(sent.value.destination).isEqualTo("/topic/tournament/$ID/reactions")

        val payload = sent.value.payload as TournamentReactionStompDto

        assertThat(payload.kind).isEqualTo(TournamentReactionKind.FIRE)
        assertThat(payload.at).isPositive()
    }

    @Test
    fun `a reaction past the budget is dropped without a word`() {
        given(tournaments.findById(ID)).willReturn(Optional.of(arena(TournamentStatus.RUNNING)))
        given(limiter.allows(7L)).willReturn(false)

        assertThat(service.react(7L, ID, TournamentReactionKind.CLAP)).isFalse()

        verify(events, never()).publishEvent(nn(any(StompSendEvent::class.java)))
    }

    @Test
    fun `an arena that is not being played takes no reactions`() {
        given(tournaments.findById(ID)).willReturn(Optional.of(arena(TournamentStatus.SCHEDULED)))

        assertThatThrownBy { service.react(7L, ID, TournamentReactionKind.WOW) }
            .isInstanceOfSatisfying(ApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT)
            }

        verify(limiter, never()).allows(7L)
    }

    @Test
    fun `an arena nobody has heard of is not found`() {
        given(tournaments.findById(ID)).willReturn(Optional.empty())

        assertThatThrownBy { service.react(7L, ID, TournamentReactionKind.GG) }
            .isInstanceOfSatisfying(ApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            }
    }

    private fun arena(status: TournamentStatus): Tournament {
        val now = Instant.now()

        return Tournament(
            id = ID,
            name = "Hourly Blitz Arena",
            slug = "hba9xk2",
            status = status,
            organizer = User(id = 1, email = "o@example.com", nickname = "o", roles = listOf(UserRole.USER)),
            startsAt = now.minus(Duration.ofMinutes(10)),
            endsAt = now.plus(Duration.ofMinutes(35)),
            durationMins = 45,
            entryFee = BigDecimal.ZERO,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val ID = "tourney000001"
    }
}
