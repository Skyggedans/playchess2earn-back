package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The payout maths, tested without a balance in sight — [payoutsFor] is pure on
 * purpose, so what the lobby advertised and what a player is paid can be proved
 * to be the same numbers.
 */
class TournamentSettlementServiceTest {
    private val service =
        TournamentSettlementService(
            mock(TournamentRepository::class.java),
            mock(TournamentPlayerRepository::class.java),
            mock(MoneyService::class.java),
            mock(TournamentBroadcaster::class.java),
            mock(ApplicationEventPublisher::class.java),
        )

    @Test
    fun aFreeTournamentPaysNobody() {
        val payouts = service.payoutsFor(tournament(), field(8))

        assertThat(payouts).isEmpty()
    }

    @Test
    fun aPaidEntryFieldSmallerThanTheLadderIsPaidTheWholePool() {
        // Two players at 5.00, 12% rake: a pool of 8.80 on a 50 / 30 / 20
        // ladder. There is no third place to pay, and its 1.76 used to stay
        // with the house -- 29.6% kept of an event advertised at 12% (EG-728).
        // The pool is split among the places that exist, in the same
        // proportions, so everything after the rake is paid.
        val paid =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("5"),
                rakeBps = 1200,
            )

        val payouts = service.payoutsFor(paid, field(2))

        assertThat(payouts.map { it.amount }).containsExactly(BigDecimal("5.50"), BigDecimal("3.30"))
        assertThat(payouts.fold(BigDecimal.ZERO) { sum, payout -> sum.add(payout.amount) })
            .isEqualByComparingTo(TournamentPrizes.poolFor(paid, entries = 2))
    }

    @Test
    fun aLonePaidEntrantIsPaidTheWholePool() {
        val paid =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("5"),
                rakeBps = 1200,
            )

        assertThat(service.payoutsFor(paid, field(1)).map { it.amount }).containsExactly(BigDecimal("4.40"))
    }

    @Test
    fun aFundedTournamentPaysTheExactAmountsTheOrganizerAdvertised() {
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("850"),
                prizeFundSplit = "500,250,100",
            )

        val payouts = service.payoutsFor(funded, field(8))

        assertThat(payouts.map { it.amount })
            .containsExactly(BigDecimal("500.00"), BigDecimal("250.00"), BigDecimal("100.00"))
        assertThat(payouts.map { it.place }).containsExactly(1, 2, 3)
    }

    @Test
    fun theFieldIsPaidInStandingsOrder() {
        // The ranked list arrives in settlement order — points, then tournament
        // performance — so what a player watched is what they are paid.
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("850"),
                prizeFundSplit = "500,250,100",
            )

        val payouts = service.payoutsFor(funded, field(5))

        assertThat(payouts.map { it.userId }).containsExactly(1L, 2L, 3L)
    }

    @Test
    fun aPaidEntryPoolIsSplitAcrossTheAdvertisedPlaces() {
        val paid =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("10"),
                rakeBps = 0,
                prizeSplitBps = "5000,3000,2000",
            )

        val payouts = service.payoutsFor(paid, field(10))

        assertThat(payouts.map { it.amount })
            .containsExactly(BigDecimal("50.00"), BigDecimal("30.00"), BigDecimal("20.00"))
    }

    @Test
    fun thePayoutsNeverExceedThePool() {
        val paid =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("7"),
                rakeBps = 1200,
                prizeSplitBps = "4000,2500,1500,1000,600,400",
            )
        val entrants = 37

        val payouts = service.payoutsFor(paid, field(entrants))
        val total = payouts.fold(BigDecimal.ZERO) { sum, it -> sum.add(it.amount) }

        assertThat(total).isLessThanOrEqualTo(TournamentPrizes.poolFor(paid, entrants.toLong()))
    }

    @Test
    fun aFieldSmallerThanTheLadderPaysOnlyWhoTurnedUp() {
        // Nobody finished fourth, so the fourth prize is not paid — and for a
        // funded event that money simply stays with the organizer.
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("850"),
                prizeFundSplit = "500,250,100",
            )

        val payouts = service.payoutsFor(funded, field(2))

        assertThat(payouts).hasSize(2)
        assertThat(payouts.map { it.amount })
            .containsExactly(BigDecimal("500.00"), BigDecimal("250.00"))
    }

    @Test
    fun anEmptyFieldPaysNothingAtAll() {
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("850"),
                prizeFundSplit = "500,250,100",
            )

        assertThat(service.payoutsFor(funded, emptyList())).isEmpty()
    }

    @Test
    fun theSponsorBoostReachesTheWinnersOnTopOfTheEntries() {
        val sponsored =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("10"),
                rakeBps = 1200,
                prizeSplitBps = "5000,3000,2000",
                sponsorAmount = BigDecimal("500"),
                sponsorSplit = "250,150,100",
            )

        val payouts = service.payoutsFor(sponsored, field(10))

        // 10 x 10 less 12% = 88 split 50/30/20, plus the sponsor's untaxed 500.
        assertThat(payouts.map { it.amount })
            .containsExactly(BigDecimal("294.00"), BigDecimal("176.40"), BigDecimal("117.60"))
    }

    @Test
    fun aPlaceWorthNothingIsNotAPayout() {
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("750"),
                prizeFundSplit = "500,250,0",
            )

        assertThat(service.payoutsFor(funded, field(8)).map { it.place })
            .containsExactly(1, 2)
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

    private fun tournament(
        prizeModel: TournamentPrizeModel = TournamentPrizeModel.FREE,
        entryFee: BigDecimal = BigDecimal.ZERO,
        rakeBps: Int = 0,
        prizeFund: BigDecimal = BigDecimal.ZERO,
        prizeFundSplit: String? = null,
        prizeSplitBps: String = Tournament.DEFAULT_SPLIT_BPS,
        sponsorAmount: BigDecimal = BigDecimal.ZERO,
        sponsorSplit: String? = null,
    ): Tournament {
        val now = Instant.parse("2026-08-03T18:00:00Z")

        return Tournament(
            id = "tourney000001",
            name = "Friday Night Blitz",
            slug = "fnb9xk2",
            organizer = user(ORGANIZER_ID),
            startsAt = now,
            endsAt = now.plus(Duration.ofMinutes(60)),
            durationMins = 60,
            prizeModel = prizeModel,
            entryFee = entryFee,
            rakeBps = rakeBps,
            prizeFund = prizeFund,
            prizeFundSplit = prizeFundSplit,
            prizeSplitBps = prizeSplitBps,
            sponsorName = "NORDWING".takeIf { sponsorAmount > BigDecimal.ZERO },
            sponsorAmount = sponsorAmount,
            sponsorSplit = sponsorSplit,
        )
    }

    private fun user(id: Long) =
        User(
            id = id,
            email = "u$id@example.com",
            nickname = "u$id",
            roles = listOf(UserRole.USER),
        )

    private companion object {
        const val ORGANIZER_ID = 99L
    }
}
