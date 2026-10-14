package com.playchess2earn.chess.tribunal

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.slf4j.LoggerFactory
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
        roundNumber: Int? = null,
    ) = TribunalCase(
        id = 1531L,
        gameId = gameId,
        roundNumber = roundNumber,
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
        roundNumber: Int? = null,
        whiteRatingDelta: Int? = null,
        blackRatingDelta: Int? = null,
    ) = SettledGameParties(
        gameId = "g1",
        whiteNickname = "cheat",
        blackNickname = "victim",
        winnerSide = winnerSide,
        stakeAmount = stake,
        rakeAmount = rake,
        settled = settled,
        roundNumber = roundNumber,
        whiteRatingDelta = whiteRatingDelta,
        blackRatingDelta = blackRatingDelta,
    )

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(FairPlayRefundService::class.java) as Logger

    @BeforeEach
    fun attachLog() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun detachLog() {
        logger.detachAppender(appender)
    }

    private fun logged(): String = appender.list.joinToString("\n") { it.formattedMessage }

    /** What the round a case names settled for, as the repository has it. */
    private fun namedRound(
        number: Int,
        parties: SettledGameParties?,
    ) {
        given(gameRepository.findSettledRound("g1", number, GameStatus.FINISHED)).willReturn(parties)
    }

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

    // ----------------------------------------- the round a case names (EG-489)

    @Test
    fun `a case refunds the round it names, not the latest`() {
        // Round 1 is the one the case is about; round 2, the latest, settled
        // too — for more.
        namedRound(1, parties(roundNumber = 1))
        given(
            gameRepository.findSettledRounds(
                nn(eq("g1")),
                nn(eq(GameStatus.FINISHED)),
                nn(any(Pageable::class.java)),
            ),
        ).willReturn(listOf(parties(stake = BigDecimal("25.00"), roundNumber = 2)))

        service.refundFromVerdict(case(roundNumber = 1), offenderUserId = 9L, now = now)

        assertThat(savedRefund().stakeAmount).isEqualByComparingTo("10.00")
        assertThat(savedRefund().roundNumber).isEqualTo(1)
    }

    @Test
    fun `a named round that moved no money refunds nothing, and says so`() {
        namedRound(1, parties(settled = false, roundNumber = 1))

        service.refundFromVerdict(case(roundNumber = 1), offenderUserId = 9L, now = now)

        verifyNothingMoved()
        assertThat(logged()).contains("1531").contains("round 1").contains("g1")
    }

    @Test
    fun `a named round with no result refunds nothing, and says so`() {
        // A voided round, or one not over: nothing for the repository to name.
        namedRound(1, null)

        service.refundFromVerdict(case(roundNumber = 1), offenderUserId = 9L, now = now)

        verifyNothingMoved()
        assertThat(logged()).contains("1531").contains("round 1").contains("g1")
    }

    @Test
    fun `a named round is never traded for the latest one`() {
        // The round the case is about settled nothing; the latest did. It is
        // not a fallback — it is another round.
        namedRound(1, null)
        given(
            gameRepository.findSettledRounds(
                nn(eq("g1")),
                nn(eq(GameStatus.FINISHED)),
                nn(any(Pageable::class.java)),
            ),
        ).willReturn(listOf(parties(roundNumber = 2)))

        service.refundFromVerdict(case(roundNumber = 1), offenderUserId = 9L, now = now)

        verifyNothingMoved()
    }

    @Test
    fun `a case opened before cases named rounds refunds the latest settled round, as before`() {
        given(
            gameRepository.findSettledRounds(
                nn(eq("g1")),
                nn(eq(GameStatus.FINISHED)),
                nn(any(Pageable::class.java)),
            ),
        ).willReturn(listOf(parties(stake = BigDecimal("25.00"), roundNumber = 2)))

        refund()

        assertThat(savedRefund().stakeAmount).isEqualByComparingTo("25.00")
        assertThat(savedRefund().roundNumber).isEqualTo(2)
    }

    @Test
    fun `the rating restored is what the named round cost the victim`() {
        // The victim sat black in round 1 and lost 12 points there; the history
        // holds a row for each rated round of the game, in no useful order.
        namedRound(1, parties(roundNumber = 1, whiteRatingDelta = 12, blackRatingDelta = -12))
        given(ratingHistoryRepository.findAllByUserIdAndGameId(7L, "g1"))
            .willReturn(listOf(history(3L, 1471.0, "g1"), history(2L, 1480.0, "g1")))
        given(ratingService.adjust(nn(any(User::class.java)), nn(any()), nn(any()), anyInt(), anyString()))
            .willReturn(12)

        service.refundFromVerdict(case(roundNumber = 1), offenderUserId = 9L, now = now)

        verify(ratingService).adjust(
            nn(eq(victim)),
            nn(eq(GameVariant.CLASSIC)),
            nn(eq(Speed.BLITZ)),
            nn(eq(12)),
            nn(eq("fairplay-restore-1531")),
        )
        assertThat(savedRefund().ratingRestored).isEqualTo(12)
    }

    @Test
    fun `a named round that cost the victim no rating restores none`() {
        // A casual round, or one rated before rounds kept their own numbers.
        namedRound(1, parties(roundNumber = 1))
        given(ratingHistoryRepository.findAllByUserIdAndGameId(7L, "g1")).willReturn(listOf(history(2L, 1480.0, "g1")))

        service.refundFromVerdict(case(roundNumber = 1), offenderUserId = 9L, now = now)

        verify(ratingService, never()).adjust(nn(any(User::class.java)), nn(any()), nn(any()), anyInt(), anyString())
        assertThat(savedRefund().ratingRestored).isNull()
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

    // ------------------------------------- an overturn returns the clawback (EG-571)

    /** What case 1531's verdict paid: 10.50 to the victim, [clawedBack] of it off the cheat. */
    private fun paidRefund(
        clawedBack: String = "9.50",
        returnedAt: Date? = null,
    ) = FairPlayRefund(
        id = 40L,
        caseId = 1531L,
        gameId = "g1",
        roundNumber = 1,
        victim = victim,
        offenderUserId = 9L,
        stakeAmount = BigDecimal("10.00"),
        feeAmount = BigDecimal("0.50"),
        refundedAmount = BigDecimal("10.50"),
        clawedBackAmount = BigDecimal(clawedBack),
        platformCoveredAmount = BigDecimal("10.50").subtract(BigDecimal(clawedBack)),
        paidAt = now,
        clawbackReturnedAt = returnedAt,
    )

    private fun verifyNothingReturned() {
        verify(moneyService, never()).credit(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(any(BalanceTxType::class.java)),
            anyString(),
            anyString(),
        )
    }

    @Test
    fun `an overturned verdict gives the accused back exactly what it clawed back, and takes nothing off the victim`() {
        val refund = paidRefund()

        given(refundRepository.findByCaseId(1531L)).willReturn(refund)
        given(refundRepository.markClawbackReturned(1531L, now)).willReturn(1)

        assertThat(service.returnClawback(1531L, now)).isSameAs(refund)

        verify(moneyService).credit(
            nn(eq(cheat)),
            nn(eq(BigDecimal("9.50"))),
            nn(eq(BalanceTxType.FAIRPLAY_CLAWBACK_RETURN)),
            nn(eq(MoneyService.REF_TRIBUNAL_CASE)),
            nn(eq("1531")),
        )
        verify(moneyService, never()).debitUpTo(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(any(BalanceTxType::class.java)),
            anyString(),
            anyString(),
        )
    }

    @Test
    fun `a verdict that refunded nobody has no clawback to return`() {
        given(refundRepository.findByCaseId(1531L)).willReturn(null)

        assertThat(service.returnClawback(1531L, now)).isNull()

        verifyNothingReturned()
    }

    /** The cheat's balance was empty when the verdict came: the platform covered all of it, and nothing was taken. */
    @Test
    fun `a verdict that clawed back nothing returns nothing, and still names its refund`() {
        val refund = paidRefund(clawedBack = "0.00")

        given(refundRepository.findByCaseId(1531L)).willReturn(refund)

        assertThat(service.returnClawback(1531L, now)).isSameAs(refund)

        verify(refundRepository, never()).markClawbackReturned(anyLong(), nn(any(Date::class.java)))
        verifyNothingReturned()
    }

    @Test
    fun `a clawback already returned is not returned again`() {
        given(refundRepository.findByCaseId(1531L)).willReturn(paidRefund(returnedAt = Date(1_700_000_000_000)))

        service.returnClawback(1531L, now)

        verify(refundRepository, never()).markClawbackReturned(anyLong(), nn(any(Date::class.java)))
        verifyNothingReturned()
    }

    /** Read as unreturned, and stamped by somebody else first: the database's answer wins. */
    @Test
    fun `a clawback the database says was stamped meanwhile is not returned again`() {
        given(refundRepository.findByCaseId(1531L)).willReturn(paidRefund())
        given(refundRepository.markClawbackReturned(1531L, now)).willReturn(0)

        service.returnClawback(1531L, now)

        verifyNothingReturned()
    }
}
