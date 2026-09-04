package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Optional

/**
 * When a player is told they have finished — and when they must not be.
 *
 * The kind was on the wire from the start and never sent, so a player's own row
 * sat still until they reloaded. Sending it is easy; sending it *only* once the
 * money has actually moved is the part worth a test. Announcing from inside the
 * loop that writes the places would be shorter and would announce a prize that
 * a refused settlement never paid.
 */
class TournamentSettledBroadcastTest {
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val broadcaster = mock(TournamentBroadcaster::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private val service =
        TournamentSettlementService(
            tournamentRepository,
            playerRepository,
            moneyService,
            broadcaster,
            eventPublisher,
        )

    @Test
    fun `a free arena tells everyone where they came, for nothing`() {
        // The place is the whole result of a free tournament, so silence there
        // would leave the one thing that happened unannounced.
        settle(tournament())

        verify(broadcaster, times(3))
            .publishSettled(anyLong(), anyString(), anyInt(), anyInt(), anyBoolean(), nn(any()))
    }

    @Test
    fun `a refused settlement announces nothing at all`() {
        // A ladder paying 100 twice out of a pot of 100 is the shape the
        // refusal exists for. Every place has already been written by the time
        // it returns, so an announcement made on the way past would be a prize
        // that never moved — the mistake `paidAt` made once.
        settle(
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("100.00"),
                prizeFundSplit = "100,100",
            ),
        )

        verify(broadcaster, never())
            .publishSettled(anyLong(), anyString(), anyInt(), anyInt(), anyBoolean(), nn(any()))
    }

    @Test
    fun `a paid arena announces only after the money has moved`() {
        // The ordering is the whole safety argument, so it is asserted rather
        // than left to the reading of where the call sits.
        settle(
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("100.00"),
                prizeFundSplit = "100",
            ),
        )

        // Sequence numbers rather than an in-order matcher stack: `settlePot`
        // takes seven parameters, and the sibling test file records that a
        // half-built stack there leaks into an unrelated failure elsewhere.
        val paid = sequenceOf(moneyService, "settlePot").single()
        val announced = sequenceOf(broadcaster, "publishSettled")

        assertThat(announced).hasSize(3)
        assertThat(announced.min()).isGreaterThan(paid)
    }

    @Test
    fun `a cancelled tournament announces nothing, because nobody finished`() {
        val tournament = tournament()

        given(tournamentRepository.findById(TOURNAMENT_ID)).willReturn(Optional.of(tournament))
        given(playerRepository.findRanked(nn(anyString()), nn(any(Pageable::class.java))))
            .willReturn(PageImpl(emptyList()))

        service.settle(TOURNAMENT_ID)

        verify(broadcaster, never())
            .publishSettled(anyLong(), anyString(), anyInt(), anyInt(), anyBoolean(), nn(any()))
    }

    private fun settle(tournament: Tournament) {
        val field = field(3)

        given(tournamentRepository.findById(TOURNAMENT_ID)).willReturn(Optional.of(tournament))
        given(playerRepository.findRanked(nn(anyString()), nn(any(Pageable::class.java))))
            .willReturn(PageImpl(field))
        given(playerRepository.save(nn(any(TournamentPlayer::class.java))))
            .willAnswer { it.arguments[0] as TournamentPlayer }

        service.settle(TOURNAMENT_ID)
    }

    /** When each call to [name] happened, on Mockito's own global clock. */
    private fun sequenceOf(
        target: Any,
        name: String,
    ): List<Int> =
        org.mockito.Mockito
            .mockingDetails(target)
            .invocations
            .filter { it.method.name == name }
            .map { it.sequenceNumber }

    private fun tournament(
        prizeModel: TournamentPrizeModel = TournamentPrizeModel.FREE,
        entryFee: BigDecimal = BigDecimal.ZERO,
        prizeFund: BigDecimal = BigDecimal.ZERO,
        prizeFundSplit: String? = null,
    ): Tournament {
        val now = Instant.parse("2026-08-03T18:00:00Z")

        return Tournament(
            id = TOURNAMENT_ID,
            name = "Friday Night Blitz",
            slug = "fnb9xk2",
            organizer = user(ORGANIZER_ID),
            status = TournamentStatus.COMPLETED,
            startsAt = now,
            endsAt = now.plus(Duration.ofMinutes(60)),
            durationMins = 60,
            prizeModel = prizeModel,
            entryFee = entryFee,
            prizeFund = prizeFund,
            prizeFundSplit = prizeFundSplit,
        )
    }

    private fun field(size: Int): List<TournamentPlayer> =
        (1..size).map { index ->
            TournamentPlayer(
                id = index.toLong(),
                tournament = tournament(),
                user = user(index.toLong()),
                points = size - index,
            )
        }

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun <T> any(type: Class<T>): T = nn(org.mockito.ArgumentMatchers.any(type))

    private fun <T> any(): T = nn(org.mockito.ArgumentMatchers.any())

    private companion object {
        const val TOURNAMENT_ID = "tourney000001"
        const val ORGANIZER_ID = 900L
    }
}
