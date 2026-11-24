package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.fairplay.FairPlayPuzzleReportService
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.PuzzlePayoutDecidedEvent
import com.playchess2earn.chess.tribunal.TribunalService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.time.Instant
import java.util.Optional

/**
 * The review a paid puzzle payout waits in (EG-824): cleared by the
 * automatic check when the risk is low and the amount small, otherwise by a
 * moderator — approved and credited, or refused, the stake clawed back, the
 * winnings returned to the players they were taken from and a Tribunal case
 * opened.
 */
class PuzzlePayoutReviewServiceTest {
    private val reviewRepository = mock(PuzzlePayoutReviewRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val sessionRepository = mock(PuzzleSessionRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val reports = mock(FairPlayPuzzleReportService::class.java)
    private val tribunalService = mock(TribunalService::class.java)
    private val events = mock(ApplicationEventPublisher::class.java)
    private val properties = PuzzleProperties()

    private val service =
        PuzzlePayoutReviewService(
            reviewRepository = reviewRepository,
            playerRepository = playerRepository,
            sessionRepository = sessionRepository,
            moneyService = moneyService,
            reports = reports,
            tribunalService = tribunalService,
            events = events,
            properties = properties,
        )

    private val duel =
        PuzzleSession(
            id = "d1",
            mode = PuzzleMode.DUEL,
            status = PuzzleSessionStatus.SETTLED,
            stake = BigDecimal("10.00"),
            pot = BigDecimal("20.00"),
            seats = 2,
        )

    private fun user(id: Long) = User(id = id, email = "p$id@example.com", nickname = "p$id", roles = listOf(UserRole.USER))

    private val winner =
        PuzzleSessionPlayer(
            id = 1L,
            session = duel,
            user = user(1L),
            payout = BigDecimal("18.00"),
            outcome = PuzzlePlayerOutcome.WON,
            payoutStatus = PuzzlePayoutStatus.UNDER_REVIEW,
        )
    private val loser = PuzzleSessionPlayer(id = 2L, session = duel, user = user(2L), outcome = PuzzlePlayerOutcome.LOST)

    private fun review(
        amount: String = "8.00",
        risk: Int? = 10,
    ) = PuzzlePayoutReview(
        id = 40L,
        sessionId = "d1",
        playerId = 1L,
        userId = 1L,
        amount = BigDecimal(amount),
        riskScore = risk,
        reasons = "",
        status = PuzzlePayoutStatus.UNDER_REVIEW,
    )

    @BeforeEach
    fun setUp() {
        given(playerRepository.findById(1L)).willReturn(Optional.of(winner))
        given(playerRepository.findBySessionId("d1")).willReturn(listOf(winner, loser))
        given(sessionRepository.findById("d1")).willReturn(Optional.of(duel))
        given(playerRepository.save(ArgumentMatchers.any(PuzzleSessionPlayer::class.java) ?: winner)).willAnswer { it.arguments[0] }
        given(reviewRepository.save(ArgumentMatchers.any(PuzzlePayoutReview::class.java) ?: review())).willAnswer { it.arguments[0] }
        given(
            reviewRepository.claim(
                ArgumentMatchers.eq(40L),
                ArgumentMatchers.any(PuzzlePayoutStatus::class.java) ?: PuzzlePayoutStatus.CREDITED,
                ArgumentMatchers.any(),
                ArgumentMatchers.any(Instant::class.java) ?: Instant.now(),
                ArgumentMatchers.any(),
            ),
        ).willReturn(1)
    }

    private fun stored(review: PuzzlePayoutReview) {
        given(reviewRepository.findById(40L)).willReturn(Optional.of(review))
        given(reviewRepository.findByStatusOrderByCreatedAtAsc(PuzzlePayoutStatus.UNDER_REVIEW)).willReturn(listOf(review))
    }

    private fun credited(
        to: Long,
        amount: String,
        type: BalanceTxType,
    ) = verify(moneyService).credit(
        ArgumentMatchers.argThat<User> { it.id == to } ?: user(to),
        ArgumentMatchers.argThat<BigDecimal> { it.compareTo(BigDecimal(amount)) == 0 } ?: BigDecimal.ZERO,
        ArgumentMatchers.eq(type) ?: type,
        ArgumentMatchers.eq(MoneyService.REF_PUZZLE_SESSION) ?: "",
        ArgumentMatchers.eq("d1") ?: "",
    )

    private fun neverCredited() =
        verify(moneyService, never()).credit(
            ArgumentMatchers.any(User::class.java) ?: user(1L),
            ArgumentMatchers.any(BigDecimal::class.java) ?: BigDecimal.ZERO,
            ArgumentMatchers.any(BalanceTxType::class.java) ?: BalanceTxType.PUZZLE_WIN,
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyString(),
        )

    @Test
    fun `settlement holds the winnings on a review row with the risk it was scored at`() {
        given(reviewRepository.findByPlayerId(1L)).willReturn(null)

        service.hold(duel, winner, BigDecimal("8.00"), PuzzleRiskScore(22, listOf(PuzzleRiskReason.CLOCK_DRIFT), 30, null, null, null, emptyMap()))

        val saved = ArgumentCaptor.forClass(PuzzlePayoutReview::class.java)

        verify(reviewRepository).save(saved.capture() ?: review())
        assertThat(saved.value.status).isEqualTo(PuzzlePayoutStatus.UNDER_REVIEW)
        assertThat(saved.value.amount).isEqualByComparingTo("8.00")
        assertThat(saved.value.riskScore).isEqualTo(22)
        assertThat(saved.value.reasons).isEqualTo("CLOCK_DRIFT")
        assertThat(saved.value.userId).isEqualTo(1L)
        neverCredited()
    }

    @Test
    fun `a low-risk small payout is credited by the automatic check and the winner is told`() {
        stored(review(amount = "8.00", risk = 10))

        assertThat(service.autoCredit()).isEqualTo(1)

        credited(to = 1L, amount = "8.00", type = BalanceTxType.PUZZLE_WIN)
        assertThat(capturedPlayer().payoutStatus).isEqualTo(PuzzlePayoutStatus.CREDITED)
        assertThat(capturedEvent().credited).isTrue()
        assertThat(capturedEvent().amount).isEqualByComparingTo("8.00")
    }

    @Test
    fun `a flagged payout waits for a moderator`() {
        stored(review(risk = properties.review.autoCreditMaxRisk))

        assertThat(service.autoCredit()).isZero()
        neverCredited()
    }

    @Test
    fun `a large payout waits for a moderator however clean it looks`() {
        stored(review(amount = properties.review.autoCreditMax.add(BigDecimal("0.01")).toPlainString(), risk = 0))

        assertThat(service.autoCredit()).isZero()
        neverCredited()
    }

    @Test
    fun `a payout whose score was never computed waits for a moderator`() {
        stored(review(risk = null))

        assertThat(service.autoCredit()).isZero()
        neverCredited()
    }

    @Test
    fun `a moderator approval credits the winnings and lifts the puzzle hold`() {
        stored(review(risk = 85))

        val decided = service.approve(40L, moderatorId = 99L)

        credited(to = 1L, amount = "8.00", type = BalanceTxType.PUZZLE_WIN)
        verify(reports).clear("d1", 1L)
        assertThat(decided.status).isEqualTo(PuzzlePayoutStatus.CREDITED)
        assertThat(decided.decidedBy).isEqualTo(99L)
    }

    @Test
    fun `a payout already decided cannot be decided again`() {
        stored(review().copy(status = PuzzlePayoutStatus.CREDITED))
        given(
            reviewRepository.claim(
                ArgumentMatchers.eq(40L),
                ArgumentMatchers.any(PuzzlePayoutStatus::class.java) ?: PuzzlePayoutStatus.CREDITED,
                ArgumentMatchers.any(),
                ArgumentMatchers.any(Instant::class.java) ?: Instant.now(),
                ArgumentMatchers.any(),
            ),
        ).willReturn(0)

        assertThatThrownBy { service.approve(40L, moderatorId = 99L) }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT)
            }
        assertThatThrownBy { service.refuse(40L, moderatorId = 99L, reason = "engine") }
            .isInstanceOf(ResponseStatusException::class.java)
        neverCredited()
    }

    @Test
    fun `a refusal credits nothing, claws the stake back, pays the pot to the other player and opens a case`() {
        stored(review(risk = 92))
        given(
            moneyService.debitUpTo(
                ArgumentMatchers.argThat<User> { it.id == 1L } ?: user(1L),
                ArgumentMatchers.any(BigDecimal::class.java) ?: BigDecimal.ZERO,
                ArgumentMatchers.eq(BalanceTxType.FAIRPLAY_CLAWBACK) ?: BalanceTxType.FAIRPLAY_CLAWBACK,
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(),
            ),
        ).willReturn(BigDecimal("10.00"))

        val decided = service.refuse(40L, moderatorId = 99L, reason = "Engine moves on every hard puzzle")

        // The winner's 8.00 never lands; their 10.00 stake comes back off them,
        // and the 18.00 the duel paid goes to the player it was won from.
        verify(moneyService, never()).credit(
            ArgumentMatchers.argThat<User> { it.id == 1L } ?: user(1L),
            ArgumentMatchers.any(BigDecimal::class.java) ?: BigDecimal.ZERO,
            ArgumentMatchers.any(BalanceTxType::class.java) ?: BalanceTxType.PUZZLE_WIN,
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyString(),
        )
        credited(to = 2L, amount = "18.00", type = BalanceTxType.FAIRPLAY_REFUND)

        verify(tribunalService).openEngineAssistanceCase(
            ArgumentMatchers.isNull(),
            ArgumentMatchers.isNull(),
            ArgumentMatchers.eq("p1") ?: "",
            ArgumentMatchers.anyString() ?: "",
            ArgumentMatchers.argThat<BigDecimal> { it.compareTo(BigDecimal("10.00")) == 0 },
        )

        assertThat(decided.status).isEqualTo(PuzzlePayoutStatus.REFUSED)
        assertThat(decided.refuseReason).isEqualTo("Engine moves on every hard puzzle")
        assertThat(capturedPlayer().payoutStatus).isEqualTo(PuzzlePayoutStatus.REFUSED)
        assertThat(capturedEvent().credited).isFalse()
    }

    @Test
    fun `a refused rush pays nobody back, because the house funded it`() {
        val solo =
            PuzzleSession(
                id = "d1",
                mode = PuzzleMode.RUSH,
                status = PuzzleSessionStatus.SETTLED,
                stake = BigDecimal("10.00"),
                pot = BigDecimal("24.00"),
                seats = 1,
            )

        given(sessionRepository.findById("d1")).willReturn(Optional.of(solo))
        given(playerRepository.findBySessionId("d1")).willReturn(listOf(winner))
        stored(review(amount = "12.56", risk = 90))
        given(
            moneyService.debitUpTo(
                ArgumentMatchers.any(User::class.java) ?: user(1L),
                ArgumentMatchers.any(BigDecimal::class.java) ?: BigDecimal.ZERO,
                ArgumentMatchers.any(BalanceTxType::class.java) ?: BalanceTxType.FAIRPLAY_CLAWBACK,
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(),
            ),
        ).willReturn(BigDecimal("10.00"))

        service.refuse(40L, moderatorId = 99L, reason = "engine")

        neverCredited()
    }

    @Test
    fun `the queue lists what is waiting, oldest first`() {
        stored(review())

        assertThat(service.queue(PuzzlePayoutStatus.UNDER_REVIEW).map { it.id }).containsExactly(40L)
    }

    private fun capturedPlayer(): PuzzleSessionPlayer {
        val saved = ArgumentCaptor.forClass(PuzzleSessionPlayer::class.java)

        verify(playerRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture() ?: winner)

        return saved.allValues.last { it.id == 1L }
    }

    private fun capturedEvent(): PuzzlePayoutDecidedEvent {
        val event = ArgumentCaptor.forClass(PuzzlePayoutDecidedEvent::class.java)

        verify(events).publishEvent(event.capture() ?: PuzzlePayoutDecidedEvent(0, "", BigDecimal.ZERO, false))

        return event.value
    }
}
