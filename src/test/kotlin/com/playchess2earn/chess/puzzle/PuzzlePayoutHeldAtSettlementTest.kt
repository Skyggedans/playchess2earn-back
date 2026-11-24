package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.math.BigDecimal
import java.time.Instant
import java.util.Optional

/**
 * A paid puzzle's winnings are credited only after the fair-play review
 * (EG-824): settlement returns the winner's stake and holds what they won on a
 * review row, while losses and refunds settle exactly as before.
 */
class PuzzlePayoutHeldAtSettlementTest {
    private val sessionRepository = mock(PuzzleSessionRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val fairPlayService = mock(PuzzleFairPlayService::class.java)
    private val reviewService = mock(PuzzlePayoutReviewService::class.java)
    private val properties = PuzzleProperties()

    private fun service(enforce: Boolean = true) =
        PuzzleSettlementService(
            sessionRepository = sessionRepository,
            playerRepository = playerRepository,
            moneyService = moneyService,
            statsService = mock(PuzzleStatsService::class.java),
            properties = properties,
            fairPlayService = fairPlayService,
            reviewService = reviewService,
            moneyProperties = MoneyProperties(enforce = enforce),
        )

    private val duel =
        PuzzleSession(
            id = "d1",
            mode = PuzzleMode.DUEL,
            status = PuzzleSessionStatus.FINISHED,
            stake = BigDecimal("10.00"),
            rakeBps = 1000,
            pot = BigDecimal("20.00"),
            seats = 2,
        )

    private var stored: List<PuzzleSessionPlayer> = emptyList()

    private fun seat(
        id: Long,
        session: PuzzleSession,
        score: Int,
    ) = PuzzleSessionPlayer(
        id = id,
        session = session,
        user = User(id = id, email = "p$id@example.com", nickname = "p$id", roles = listOf(UserRole.USER)),
        score = score,
        solved = if (score > 0) 1 else 0,
        finishedAt = Instant.now(),
    )

    private fun seated(
        session: PuzzleSession,
        vararg players: PuzzleSessionPlayer,
    ) {
        stored = players.toList()

        given(sessionRepository.findById(session.id)).willReturn(Optional.of(session))
        given(playerRepository.findBySessionId(session.id)).willAnswer { stored }
        given(playerRepository.save(ArgumentMatchers.any(PuzzleSessionPlayer::class.java) ?: players[0])).willAnswer { call ->
            val saved = call.arguments[0] as PuzzleSessionPlayer

            stored = stored.map { if (it.id == saved.id) saved else it }
            saved
        }
        given(sessionRepository.save(ArgumentMatchers.any(PuzzleSession::class.java) ?: session)).willAnswer { it.arguments[0] }
        given(
            fairPlayService.assess(
                ArgumentMatchers.any(PuzzleSession::class.java) ?: session,
                ArgumentMatchers.anyList<PuzzleSessionPlayer>() ?: emptyList(),
            ),
        ).willReturn(mapOf(1L to PuzzleRiskScore(12, emptyList(), 30, null, null, null, emptyMap())))
    }

    @BeforeEach
    fun reset() {
        stored = emptyList()
    }

    @Test
    fun `a duel winner gets their stake back now and their winnings held for review`() {
        seated(duel, seat(1L, duel, score = 3), seat(2L, duel, score = 0))

        service().settle("d1")

        @Suppress("UNCHECKED_CAST")
        val payouts = ArgumentCaptor.forClass(Map::class.java) as ArgumentCaptor<Map<Long, BigDecimal>>

        verify(moneyService).settlePot(
            ArgumentMatchers.eq(MoneyService.REF_PUZZLE_SESSION) ?: "",
            ArgumentMatchers.eq("d1") ?: "",
            ArgumentMatchers.anyMap<Long, BigDecimal>() ?: emptyMap(),
            payouts.capture() ?: emptyMap(),
            ArgumentMatchers.eq(BalanceTxType.PUZZLE_WIN) ?: BalanceTxType.PUZZLE_WIN,
            ArgumentMatchers.eq(BalanceTxType.PUZZLE_LOSS) ?: BalanceTxType.PUZZLE_LOSS,
            ArgumentMatchers.anyMap<Long, BalanceTxType>() ?: emptyMap(),
        )

        // The winner nets nothing at settlement: the stake back, the winnings held.
        assertThat(payouts.value[1L]).isEqualByComparingTo("10.00")
        assertThat(payouts.value[2L] ?: BigDecimal.ZERO).isEqualByComparingTo("0")

        verify(reviewService).hold(
            ArgumentMatchers.any(PuzzleSession::class.java) ?: duel,
            ArgumentMatchers.argThat<PuzzleSessionPlayer> { it.id == 1L } ?: stored[0],
            ArgumentMatchers.argThat<BigDecimal> { it.compareTo(BigDecimal("8.00")) == 0 } ?: BigDecimal.ZERO,
            ArgumentMatchers.argThat<PuzzleRiskScore?> { it?.score == 12 },
        )

        val winner = stored.single { it.id == 1L }
        val loser = stored.single { it.id == 2L }

        assertThat(winner.payoutStatus).isEqualTo(PuzzlePayoutStatus.UNDER_REVIEW)
        assertThat(winner.payout).isEqualByComparingTo("18.00")
        assertThat(loser.payoutStatus).isEqualTo(PuzzlePayoutStatus.NONE)

        verify(moneyService, never()).credit(
            ArgumentMatchers.any(User::class.java) ?: winner.user,
            ArgumentMatchers.any(BigDecimal::class.java) ?: BigDecimal.ZERO,
            ArgumentMatchers.any(BalanceTxType::class.java) ?: BalanceTxType.PUZZLE_WIN,
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyString(),
        )
    }

    @Test
    fun `a duel nobody solved refunds both stakes and holds nothing`() {
        seated(duel, seat(1L, duel, score = 0), seat(2L, duel, score = 0))

        service().settle("d1")

        verifyNoInteractions(reviewService)
        assertThat(stored.map { it.payoutStatus }).containsOnly(PuzzlePayoutStatus.NONE)
    }

    @Test
    fun `with money not enforced nothing is held, because nothing moves`() {
        seated(duel, seat(1L, duel, score = 3), seat(2L, duel, score = 0))

        service(enforce = false).settle("d1")

        verifyNoInteractions(reviewService)
    }

    @Test
    fun `a session that never started refunds as it always has`() {
        val canceled = duel.copy(status = PuzzleSessionStatus.CANCELED)

        seated(canceled, seat(1L, canceled, score = 0))

        service().settle("d1")

        verifyNoInteractions(reviewService)
        verify(moneyService).cancelReserve(MoneyService.REF_PUZZLE_SESSION, "d1")
    }
}
