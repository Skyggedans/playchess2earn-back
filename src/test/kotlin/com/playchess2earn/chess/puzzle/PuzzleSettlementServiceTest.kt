package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Instant

/**
 * The payout maths, tested without a balance in sight — [payoutsFor] is pure on
 * purpose so every mode's split can be checked directly.
 */
class PuzzleSettlementServiceTest {
    private val properties = PuzzleProperties()

    private val service =
        PuzzleSettlementService(
            mock(PuzzleSessionRepository::class.java),
            mock(PuzzleSessionPlayerRepository::class.java),
            mock(MoneyService::class.java),
            mock(PuzzleStatsService::class.java),
            properties,
            mock(PuzzleFairPlayService::class.java),
            mock(PuzzlePayoutReviewService::class.java),
            com.playchess2earn.chess.money.MoneyProperties(enforce = true),
        )

    @Test
    fun rushPaysTheMultiplierLessRakeOnceTheTargetIsReached() {
        val session = rush(stake = "10", target = 10, multiplierBps = 24000, rakeBps = 600)
        val payouts = service.payoutsFor(session, listOf(player(1L, solved = 10)))

        // 10 x 2.4 = 24 gross, less 6% rake.
        assertThat(payouts.single().amount).isEqualByComparingTo("22.56")
        assertThat(payouts.single().outcome).isEqualTo(PuzzlePlayerOutcome.CASHED_OUT)
    }

    @Test
    fun rushPaysNothingBelowTheTarget() {
        val session = rush(stake = "10", target = 10, multiplierBps = 24000, rakeBps = 600)
        val payouts = service.payoutsFor(session, listOf(player(1L, solved = 9)))

        assertThat(payouts.single().amount).isEqualByComparingTo("0")
        assertThat(payouts.single().outcome).isEqualTo(PuzzlePlayerOutcome.LOST)
    }

    @Test
    fun rushShipsWithANonZeroRakeUnlikeTheMockup() {
        // A flat "10 solves at 2.4x, rake 0" is a money printer for a strong
        // player sitting in a low rating band — there is nothing to absorb it.
        assertThat(properties.modeOrNull(PuzzleMode.RUSH)?.rakeBps).isGreaterThan(0)
        assertThat(properties.modeOrNull(PuzzleMode.RUSH)?.dailyPayoutCap).isNotNull()
    }

    @Test
    fun theDuelWinnerTakesThePotLessRake() {
        val session = duel(stake = "10", rakeBps = 1000)

        val payouts =
            service.payoutsFor(
                session,
                listOf(player(1L, score = 5, solved = 1), player(2L, score = 0)),
            )

        assertThat(payouts.first { it.userId == 1L }.amount).isEqualByComparingTo("18.00")
        assertThat(payouts.first { it.userId == 2L }.amount).isEqualByComparingTo("0")
    }

    @Test
    fun aDuelIsDecidedByWhoGotThereFirstWhenScoresAreLevel() {
        val session = duel(stake = "10", rakeBps = 1000)

        val payouts =
            service.payoutsFor(
                session,
                listOf(
                    player(1L, score = 3, finishedAt = Instant.parse("2026-08-01T10:00:05Z")),
                    player(2L, score = 3, finishedAt = Instant.parse("2026-08-01T10:00:02Z")),
                ),
            )

        assertThat(payouts.first { it.userId == 2L }.amount).isEqualByComparingTo("18.00")
        assertThat(payouts.first { it.userId == 1L }.amount).isEqualByComparingTo("0")
    }

    @Test
    fun aRacePodiumSplitsTheProportionsFromTheDesign() {
        val session = ranked(PuzzleMode.RACE, stake = "10", seats = 6, rakeBps = 800)

        val payouts =
            service.payoutsFor(
                session,
                (1L..6L).map { player(it, score = (7 - it).toInt()) },
            )

        val prize = BigDecimal("55.20") // 60 pot less 8% rake.

        assertThat(payouts[0].amount.add(payouts[1].amount).add(payouts[2].amount))
            .isEqualByComparingTo(prize)
        assertThat(payouts[0].place).isEqualTo(1)
        assertThat(payouts[3].amount).isEqualByComparingTo("0")
    }

    @Test
    fun theCentsAPercentageSplitCannotDivideGoToTheTopRank() {
        // 50/30/20 of an odd prize does not land on whole cents; the remainder
        // must go somewhere explicit rather than evaporating or being paid twice.
        val session = ranked(PuzzleMode.RACE, stake = "3.33", seats = 3, rakeBps = 700)

        val payouts = service.payoutsFor(session, (1L..3L).map { player(it, score = (4 - it).toInt()) })
        val total = payouts.fold(BigDecimal.ZERO) { acc, p -> acc.add(p.amount) }
        val prize =
            session.pot
                .multiply(BigDecimal(9300))
                .divide(BigDecimal(10000), 2, java.math.RoundingMode.DOWN)

        assertThat(total).isEqualByComparingTo(prize)
    }

    @Test
    fun noSplitEverPaysOutMoreThanThePot() {
        // A payout above the pot is a house liability nobody funded.
        listOf(PuzzleMode.RACE, PuzzleMode.TOURNAMENT).forEach { mode ->
            val seats = properties.modeOrNull(mode)!!.seats
            val session = ranked(mode, stake = "5", seats = seats, rakeBps = 0)

            val payouts =
                service.payoutsFor(
                    session,
                    (1L..seats.toLong()).map { player(it, score = (seats - it).toInt()) },
                )

            val total = payouts.fold(BigDecimal.ZERO) { acc, p -> acc.add(p.amount) }

            assertThat(total).isLessThanOrEqualTo(session.pot)
        }
    }

    @Test
    fun aTournamentSplitsFiveWays() {
        val session = ranked(PuzzleMode.TOURNAMENT, stake = "5", seats = 24, rakeBps = 1200)

        val payouts =
            service.payoutsFor(
                session,
                (1L..24L).map { player(it, score = (25 - it).toInt()) },
            )

        assertThat(payouts.count { it.amount.signum() > 0 }).isEqualTo(5)
        assertThat(payouts.count { it.outcome == PuzzlePlayerOutcome.PLACED }).isEqualTo(5)
    }

    @Test
    fun aFreeSessionPaysNobodyWhateverHappened() {
        val session =
            PuzzleSession(
                id = "s1",
                mode = PuzzleMode.FREE,
                status = PuzzleSessionStatus.FINISHED,
            )

        val payouts = service.payoutsFor(session, listOf(player(1L, solved = 1)))

        assertThat(payouts.single().amount).isEqualByComparingTo("0")
        assertThat(payouts.single().outcome).isEqualTo(PuzzlePlayerOutcome.WON)
    }

    private fun rush(
        stake: String,
        target: Int,
        multiplierBps: Int,
        rakeBps: Int,
    ) = PuzzleSession(
        id = "s1",
        mode = PuzzleMode.RUSH,
        status = PuzzleSessionStatus.FINISHED,
        stake = BigDecimal(stake),
        rakeBps = rakeBps,
        pot =
            BigDecimal(stake)
                .multiply(BigDecimal(multiplierBps))
                .divide(BigDecimal(10000), 2, java.math.RoundingMode.DOWN),
        seats = 1,
        targetSolves = target,
        multiplierBps = multiplierBps,
    )

    private fun duel(
        stake: String,
        rakeBps: Int,
    ) = PuzzleSession(
        id = "s1",
        mode = PuzzleMode.DUEL,
        status = PuzzleSessionStatus.FINISHED,
        stake = BigDecimal(stake),
        rakeBps = rakeBps,
        pot = BigDecimal(stake).multiply(BigDecimal(2)),
        seats = 2,
    )

    private fun ranked(
        mode: PuzzleMode,
        stake: String,
        seats: Int,
        rakeBps: Int,
    ) = PuzzleSession(
        id = "s1",
        mode = mode,
        status = PuzzleSessionStatus.FINISHED,
        stake = BigDecimal(stake),
        rakeBps = rakeBps,
        pot = BigDecimal(stake).multiply(BigDecimal(seats)),
        seats = seats,
    )

    private fun player(
        userId: Long,
        score: Int = 0,
        solved: Int = 0,
        finishedAt: Instant? = null,
    ) = PuzzleSessionPlayer(
        id = userId,
        session = PuzzleSession(id = "s1", mode = PuzzleMode.RUSH, status = PuzzleSessionStatus.FINISHED),
        user =
            User(
                id = userId,
                email = "p$userId@example.com",
                nickname = "player$userId",
                roles = listOf(UserRole.USER),
            ),
        score = score,
        solved = solved,
        finishedAt = finishedAt,
    )
}
