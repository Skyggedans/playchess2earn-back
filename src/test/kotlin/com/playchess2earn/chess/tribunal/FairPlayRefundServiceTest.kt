package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.SettledGameParties
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.FairPlayRefund
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingHistory
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.event.FairPlayRefundPaidEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.Pageable
import java.math.BigDecimal
import java.util.Date
import java.util.Optional

/**
 * Paying back the player who lost a staked game to a confirmed cheat.
 *
 * "Winnings from the flagged games returned" has been the published sentence for
 * engine assistance since the case type shipped; until this service existed, a
 * guilty verdict punished the cheat and left the person they beat exactly as they
 * were.
 */
class FairPlayRefundServiceTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val refundRepository = mock(FairPlayRefundRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val ratingHistoryRepository = mock(RatingHistoryRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private val service =
        FairPlayRefundService(
            gameRepository,
            moneyService,
            refundRepository,
            userRepository,
            ratingService,
            ratingHistoryRepository,
            eventPublisher,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val now = Date()

    private fun user(
        id: Long,
        nickname: String,
    ) = User(id = id, email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    private val cheat = user(9L, "cheat")
    private val victim = user(7L, "victim")

    private fun case(
        type: TribunalCaseType = TribunalCaseType.ENGINE_ASSISTANCE,
        gameId: String? = "g1",
    ) = TribunalCase(
        id = 1531L,
        gameId = gameId,
        type = type,
        accusedNickname = "cheat",
        status = CaseStatus.RESOLVED,
        verdict = Verdict.GUILTY,
    )

    private fun parties(
        winnerSide: GameSide? = GameSide.WHITE,
        stake: BigDecimal? = BigDecimal("10.00"),
        rake: BigDecimal? = BigDecimal("0.50"),
        settled: Boolean? = true,
    ) = SettledGameParties(
        gameId = "g1",
        whiteNickname = "cheat",
        blackNickname = "victim",
        winnerSide = winnerSide,
        stakeAmount = stake,
        rakeAmount = rake,
        settled = settled,
    )

    @BeforeEach
    fun setUp() {
        given(gameRepository.findSettledParties("g1")).willReturn(parties())
        given(userRepository.findByNickname("victim")).willReturn(victim)
        given(userRepository.findById(9L)).willReturn(Optional.of(cheat))
        given(refundRepository.existsByCaseId(1531L)).willReturn(false)
        given(refundRepository.save(nn(any(FairPlayRefund::class.java)))).willAnswer { it.getArgument(0) }
        given(
            moneyService.debitUpTo(
                nn(any(User::class.java)),
                nn(any(BigDecimal::class.java)),
                nn(any(BalanceTxType::class.java)),
                anyString(),
                anyString(),
            ),
        ).willReturn(BigDecimal("10.50"))
    }

    private fun refund() = service.refundFromVerdict(case(), offenderUserId = 9L, now = now)

    private fun savedRefund(): FairPlayRefund {
        val captor = ArgumentCaptor.forClass(FairPlayRefund::class.java)

        verify(refundRepository).save(nn(captor.capture()))

        return captor.value
    }

    private fun verifyNothingMoved() {
        verify(refundRepository, never()).save(nn(any(FairPlayRefund::class.java)))
        verify(moneyService, never()).credit(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(any(BalanceTxType::class.java)),
            anyString(),
            anyString(),
        )
    }

    // ------------------------------------------------------ who gets paid

    @Test
    fun `the victim is the other player on the case game`() {
        refund()

        assertThat(savedRefund().victim.id).isEqualTo(7L)
        verify(moneyService).credit(
            nn(eq(victim)),
            nn(any(BigDecimal::class.java)),
            nn(eq(BalanceTxType.FAIRPLAY_REFUND)),
            nn(eq(MoneyService.REF_TRIBUNAL_CASE)),
            nn(eq("1531")),
        )
    }

    /**
     * The mockup's premise fails here for the most common engine case: the
     * auto-detector opens cases with `gameId = null`, so until a case can carry
     * the games it was opened over, there is nobody to identify.
     */
    @Test
    fun `a verdict delivered while the next round is played refunds the round that settled`() {
        // The rematch cleared the games row for round 2; the round's own record
        // is what still says who won what, and for how much (EG-434).
        given(gameRepository.findSettledParties("g1"))
            .willReturn(parties(winnerSide = null, stake = null, rake = null, settled = null))
        given(
            gameRepository.findSettledRounds(
                nn(eq("g1")),
                nn(eq(GameStatus.FINISHED)),
                nn(any(Pageable::class.java)),
            ),
        ).willReturn(listOf(parties()))

        refund()

        assertThat(savedRefund().stakeAmount).isEqualByComparingTo("10.00")
        assertThat(savedRefund().feeAmount).isEqualByComparingTo("0.50")
    }

    @Test
    fun `a case with no game id refunds nothing`() {
        service.refundFromVerdict(case(gameId = null), offenderUserId = 9L, now = now)

        verifyNothingMoved()
    }

    @Test
    fun `a drawn game refunds nothing`() {
        given(gameRepository.findSettledParties("g1")).willReturn(parties(winnerSide = null))

        refund()

        // A draw refunded both stakes at settlement; nothing was taken.
        verifyNothingMoved()
    }

    @Test
    fun `a game the accused did not win refunds nothing`() {
        given(gameRepository.findSettledParties("g1")).willReturn(parties(winnerSide = GameSide.BLACK))

        refund()

        verifyNothingMoved()
    }

    /**
     * Gated on the game's own settled snapshot, never on the live `enforce` flag:
     * that says what the platform does today, and would both repay games where no
     * money moved and skip games settled before enforcement was switched off.
     */
    @Test
    fun `an unsettled game refunds nothing`() {
        given(gameRepository.findSettledParties("g1")).willReturn(parties(settled = false))

        refund()

        verifyNothingMoved()
    }

    @Test
    fun `a case type that promises no clawback refunds nothing`() {
        service.refundFromVerdict(case(type = TribunalCaseType.SANDBAGGING), offenderUserId = 9L, now = now)

        verifyNothingMoved()
    }

    // ---------------------------------------------------------- the money

    @Test
    fun `the victim is paid the stake plus the service fee`() {
        refund()

        val saved = savedRefund()

        // $10.00 lost, plus the 5% the platform took on a game it should never
        // have settled. The mockup's $10.50, arrived at rather than copied.
        assertThat(saved.stakeAmount).isEqualByComparingTo("10.00")
        assertThat(saved.feeAmount).isEqualByComparingTo("0.50")
        assertThat(saved.refundedAmount).isEqualByComparingTo("10.50")
    }

    @Test
    fun `an older game with no recorded rake still refunds the stake`() {
        given(gameRepository.findSettledParties("g1")).willReturn(parties(rake = null))

        refund()

        assertThat(savedRefund().refundedAmount).isEqualByComparingTo("10.00")
    }

    @Test
    fun `the clawback takes only what the offender still has`() {
        given(
            moneyService.debitUpTo(
                nn(any(User::class.java)),
                nn(any(BigDecimal::class.java)),
                nn(any(BalanceTxType::class.java)),
                anyString(),
                anyString(),
            ),
        ).willReturn(BigDecimal("4.00"))

        refund()

        verify(moneyService).debitUpTo(
            nn(eq(cheat)),
            nn(eq(BigDecimal("10.50"))),
            nn(eq(BalanceTxType.FAIRPLAY_CLAWBACK)),
            nn(eq(MoneyService.REF_TRIBUNAL_CASE)),
            nn(eq("1531")),
        )
        assertThat(savedRefund().clawedBackAmount).isEqualByComparingTo("4.00")
    }

    /**
     * The victim is made whole whatever the offender's balance looks like weeks
     * after the fact. That promise does not get to depend on a cheat's solvency.
     */
    @Test
    fun `the shortfall is recorded as platform covered and the victim is still paid in full`() {
        given(
            moneyService.debitUpTo(
                nn(any(User::class.java)),
                nn(any(BigDecimal::class.java)),
                nn(any(BalanceTxType::class.java)),
                anyString(),
                anyString(),
            ),
        ).willReturn(BigDecimal("4.00"))

        refund()

        val saved = savedRefund()

        assertThat(saved.platformCoveredAmount).isEqualByComparingTo("6.50")
        assertThat(saved.refundedAmount).isEqualByComparingTo("10.50")
        verify(moneyService).credit(
            nn(eq(victim)),
            nn(eq(BigDecimal("10.50"))),
            nn(eq(BalanceTxType.FAIRPLAY_REFUND)),
            nn(eq(MoneyService.REF_TRIBUNAL_CASE)),
            nn(eq("1531")),
        )
    }

    @Test
    fun `a second resolution of the same case refunds nothing`() {
        given(refundRepository.existsByCaseId(1531L)).willReturn(true)

        refund()

        verifyNothingMoved()
    }

    @Test
    fun `a refund publishes the refund event`() {
        refund()

        val event = ArgumentCaptor.forClass(FairPlayRefundPaidEvent::class.java)

        verify(eventPublisher).publishEvent(nn(event.capture()))
        assertThat(event.value.victimUserId).isEqualTo(7L)
        assertThat(event.value.gameId).isEqualTo("g1")
        assertThat(event.value.amountUsd).isEqualByComparingTo("10.50")
    }

    // --------------------------------------------------------- the rating

    private fun history(
        id: Long,
        rating: Double,
        gameId: String,
    ) = RatingHistory(
        id = id,
        user = victim,
        variant = GameVariant.CLASSIC,
        speed = Speed.BLITZ,
        rating = rating,
        rd = 61.0,
        volatility = 0.0592,
        gameId = gameId,
    )

    @Test
    fun `the points credited are the ones that game cost`() {
        val atGame = history(2L, 1492.0, "g1")

        given(ratingHistoryRepository.findAllByUserIdAndGameId(7L, "g1")).willReturn(listOf(atGame))
        given(
            ratingHistoryRepository.findAllByUserIdAndVariantAndSpeedOrderByCreatedAtAsc(
                7L,
                GameVariant.CLASSIC,
                Speed.BLITZ,
            ),
        ).willReturn(listOf(history(1L, 1500.0, "g0"), atGame))
        given(ratingService.adjust(nn(any(User::class.java)), nn(any()), nn(any()), anyInt(), anyString()))
            .willReturn(8)

        refund()

        verify(ratingService).adjust(
            nn(eq(victim)),
            nn(eq(GameVariant.CLASSIC)),
            nn(eq(Speed.BLITZ)),
            nn(eq(8)),
            nn(eq("fairplay-restore-1531")),
        )
        assertThat(savedRefund().ratingRestored).isEqualTo(8)
    }

    /** A casual game, or one played before the history backfill. Money still moves. */
    @Test
    fun `a victim with no rating history for that game is still paid`() {
        given(ratingHistoryRepository.findAllByUserIdAndGameId(7L, "g1")).willReturn(emptyList())

        refund()

        assertThat(savedRefund().ratingRestored).isNull()
        assertThat(savedRefund().refundedAmount).isEqualByComparingTo("10.50")
        verify(ratingService, never()).adjust(nn(any(User::class.java)), nn(any()), nn(any()), anyInt(), anyString())
    }

    /** Their first game in the category: no "before" to measure the loss against. */
    @Test
    fun `a game with no preceding snapshot restores no rating`() {
        val atGame = history(1L, 1492.0, "g1")

        given(ratingHistoryRepository.findAllByUserIdAndGameId(7L, "g1")).willReturn(listOf(atGame))
        given(
            ratingHistoryRepository.findAllByUserIdAndVariantAndSpeedOrderByCreatedAtAsc(
                7L,
                GameVariant.CLASSIC,
                Speed.BLITZ,
            ),
        ).willReturn(listOf(atGame))

        refund()

        assertThat(savedRefund().ratingRestored).isNull()
    }
}
