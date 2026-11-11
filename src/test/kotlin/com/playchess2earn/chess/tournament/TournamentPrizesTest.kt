package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The prize maths, tested without a balance in sight — [TournamentPrizes] is
 * pure so what the lobby advertised and what settlement pays can be proved to
 * be the same numbers.
 */
class TournamentPrizesTest {
    @Test
    fun aFreeTournamentHasNoPoolAndNoPlaces() {
        val free = tournament()

        assertThat(TournamentPrizes.poolFor(free, entries = 254)).isEqualByComparingTo("0")
        assertThat(TournamentPrizes.placesFor(free, BigDecimal.ZERO, entries = 10)).isEmpty()
    }

    @Test
    fun aFundedTournamentPaysTheExactAmountsTheOrganizerAdvertised() {
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("850"),
                prizeFundSplit = "500,250,100",
            )
        val pool = TournamentPrizes.poolFor(funded, entries = 3)

        assertThat(pool).isEqualByComparingTo("850")
        assertThat(TournamentPrizes.placesFor(funded, pool, entries = 10).map { it.amount })
            .containsExactly(BigDecimal("500.00"), BigDecimal("250.00"), BigDecimal("100.00"))
    }

    @Test
    fun aFundedPoolDoesNotGrowWithTheField() {
        // The number was guaranteed before anyone registered; more entrants must
        // not silently inflate it.
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("850"),
                prizeFundSplit = "500,250,100",
            )

        assertThat(TournamentPrizes.poolFor(funded, entries = 3))
            .isEqualByComparingTo(TournamentPrizes.poolFor(funded, entries = 300))
    }

    @Test
    fun aPaidEntryPoolIsTheEntriesLessTheRake() {
        val paid =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("10"),
                rakeBps = 1200,
            )

        // 254 x 10 = 2540 gross, less 12%.
        assertThat(TournamentPrizes.poolFor(paid, entries = 254)).isEqualByComparingTo("2235.20")
    }

    @Test
    fun aPaidEntryPoolGrowsWithEveryJoin() {
        val paid =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("10"),
                rakeBps = 1200,
            )

        assertThat(TournamentPrizes.poolFor(paid, entries = 10))
            .isLessThan(TournamentPrizes.poolFor(paid, entries = 11))
    }

    @Test
    fun aPaidEntryPoolIsSplitByBasisPointsBestPlaceFirst() {
        val paid =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("10"),
                rakeBps = 0,
                prizeSplitBps = "5000,3000,2000",
            )
        val pool = TournamentPrizes.poolFor(paid, entries = 10)

        assertThat(TournamentPrizes.placesFor(paid, pool, entries = 10).map { it.amount })
            .containsExactly(BigDecimal("50.00"), BigDecimal("30.00"), BigDecimal("20.00"))
    }

    @Test
    fun theUndividableCentsGoToFirstPlace() {
        // An even three-way split of 100 leaves a cent that has to land
        // somewhere; splitting it three ways is not an option and paying out
        // more than the pool never is.
        val shares = TournamentPrizes.splitByBps(BigDecimal("100.00"), listOf(3333, 3333, 3333))

        assertThat(shares).containsExactly(BigDecimal("33.34"), BigDecimal("33.33"), BigDecimal("33.33"))
        assertThat(shares.fold(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("100.00")
    }

    @Test
    fun theSharesNeverSumToMoreThanThePool() {
        val shares = TournamentPrizes.splitByBps(BigDecimal("2235.20"), listOf(4000, 2500, 1500, 1000, 600, 400))

        assertThat(shares.fold(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("2235.20")
    }

    @Test
    fun theSponsorBoostIsAddedOnTopAndNeverRaked() {
        val sponsored =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("10"),
                rakeBps = 1200,
                prizeSplitBps = "5000,3000,2000",
                sponsorAmount = BigDecimal("500"),
                sponsorSplit = "250,150,100",
            )
        val pool = TournamentPrizes.poolFor(sponsored, entries = 10)

        // 10 x 10 = 100 gross, less 12% = 88, plus the sponsor's untaxed 500.
        assertThat(pool).isEqualByComparingTo("588.00")

        val places = TournamentPrizes.placesFor(sponsored, pool, entries = 10)

        assertThat(places.map { it.amount })
            .containsExactly(BigDecimal("294.00"), BigDecimal("176.40"), BigDecimal("117.60"))
        assertThat(places.map { it.sponsorBoost })
            .containsExactly(BigDecimal("250.00"), BigDecimal("150.00"), BigDecimal("100.00"))
        assertThat(places.first().base).isEqualByComparingTo("44.00")
    }

    @Test
    fun aSponsorCanBoostAFundedTournamentToo() {
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("1000"),
                prizeFundSplit = "500,300,200",
                sponsorAmount = BigDecimal("500"),
                sponsorSplit = "250,150,100",
            )
        val pool = TournamentPrizes.poolFor(funded, entries = 20)

        assertThat(pool).isEqualByComparingTo("1500")
        assertThat(TournamentPrizes.placesFor(funded, pool, entries = 10).map { it.amount })
            .containsExactly(BigDecimal("750.00"), BigDecimal("450.00"), BigDecimal("300.00"))
    }

    @Test
    fun placesWorthNothingAreNotOfferedAsPrizes() {
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("750"),
                prizeFundSplit = "500,250,0",
            )

        assertThat(TournamentPrizes.placesFor(funded, BigDecimal("750"), entries = 10).map { it.place })
            .containsExactly(1, 2)
    }

    @Test
    fun anEmptyPaidFieldHasNothingToSplit() {
        val paid = tournament(prizeModel = TournamentPrizeModel.PAID_ENTRY, entryFee = BigDecimal("10"))
        val pool = TournamentPrizes.poolFor(paid, entries = 0)

        assertThat(pool).isEqualByComparingTo("0")
        assertThat(TournamentPrizes.placesFor(paid, pool, entries = 10)).isEmpty()
    }

    @Test
    fun theRakeRoundsInTheHousesDisfavourNotThePlayers() {
        // 1 cent at 33% must not round the pool up past what was collected.
        assertThat(TournamentPrizes.afterRake(BigDecimal("0.01"), 3300)).isEqualByComparingTo("0.00")
        assertThat(TournamentPrizes.afterRake(BigDecimal("10.00"), 1200)).isEqualByComparingTo("8.80")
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
            name = "Scandinavian Defence Rapid",
            slug = "sdr7k2p",
            organizer =
                User(
                    id = 1L,
                    email = "organizer@example.com",
                    nickname = "organizer",
                    roles = listOf(UserRole.USER),
                ),
            startsAt = now,
            endsAt = now.plus(Duration.ofMinutes(45)),
            durationMins = 45,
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
}
