package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.BalanceTransaction
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeast
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * Leaving a scheduled tournament gives back the entry fee and nothing else
 * (EG-613), against a real [MoneyService] over a stubbed ledger.
 *
 * The escrow key is the tournament, so one person can hold three kinds of money
 * under it: their own entry fee, the organizer's prize fund and the brand's
 * prize boost. Only the first is theirs to take back by leaving; the other two
 * are still advertised by the event and settlement charges them later.
 */
class TournamentLeaveRefundTest {
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val userBalanceRepository = mock(UserBalanceRepository::class.java)
    private val ledger = mock(BalanceTransactionRepository::class.java)

    private val someone = user(7L)

    private var tournament = event()

    private fun event(
        funder: Long? = null,
        boost: BigDecimal = BigDecimal.ZERO,
    ) =
        Tournament(
            id = "tourney000001",
            name = "Friday Night Blitz",
            slug = "fnb9xk2",
            visibility = TournamentVisibility.PUBLIC,
            inviteToken = null,
            status = TournamentStatus.SCHEDULED,
            organizer = user(1L),
            startsAt = Instant.now().plus(Duration.ofHours(1)),
            endsAt = Instant.now().plus(Duration.ofHours(2)),
            durationMins = 60,
            maxPlayers = 100,
            minReputation = 0,
            prizeModel = TournamentPrizeModel.PAID_ENTRY,
            entryFee = BigDecimal("10"),
            sponsorFunderUserId = funder,
            sponsorAmount = boost,
        )

    private fun service() =
        TournamentService(
            tournamentRepository,
            playerRepository,
            mock(TournamentReminderRepository::class.java),
            mock(TournamentEntrantResolver::class.java),
            MoneyService(userBalanceRepository, ledger, MoneyProperties(enforce = true)),
            mock(ResponsibleGuard::class.java),
            MoneyProperties(enforce = true),
            TournamentProperties(paidEnabled = true),
            mock(TournamentGuard::class.java),
            mock(TournamentSettlementService::class.java),
            object : SponsorPort {
                override fun resolveFunding(
                    sponsorId: Long,
                    campaignId: Long?,
                    actorUserId: Long,
                    youth: Boolean,
                    eventStartsAt: Instant,
                ) =
                    SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED)

                override fun attachToCampaign(campaignId: Long, tournamentId: String, boost: BigDecimal) = false
            },
        )

    @Test
    fun `a brand's billing member who also entered gets the entry fee back and the boost stays held`() {
        tournament = event(funder = 7L, boost = BigDecimal("250"))
        leaveHolding(entry = "10", other = "250")

        assertThat(releasedTotal()).isEqualByComparingTo("10")
    }

    @Test
    fun `a player who also holds other money under the event gets only the entry fee back`() {
        leaveHolding(entry = "10", other = "100")

        assertThat(releasedTotal()).isEqualByComparingTo("10")
    }

    @Test
    fun `a plain entrant gets the whole entry fee back`() {
        leaveHolding(entry = "10", other = null)

        assertThat(releasedTotal()).isEqualByComparingTo("10")
    }

    /** [someone] enters for [entry] and also holds [other] (a fund or a boost) under the same tournament. */
    private fun leaveHolding(
        entry: String,
        other: String?,
    ) {
        val holds = listOfNotNull(entry, other).map { hold(it) }
        val entered = TournamentPlayer(id = 1L, tournament = tournament, user = someone, entryPaid = BigDecimal(entry))

        // Read under the event's row lock since EG-625; the plain read stands
        // in for it here, the lock itself being TournamentLeaveCancelRaceTest's.
        given(tournamentRepository.findByIdForUpdate(tournament.id)).willReturn(tournament)
        given(playerRepository.findByTournamentIdAndUserId(nn(anyString()), anyLong())).willReturn(entered)
        given(ledger.findAllByReferenceTypeAndReferenceId(MoneyService.REF_TOURNAMENT, tournament.id)).willReturn(holds)
        given(userBalanceRepository.findByUserIdAndCurrency(7L, "USD"))
            .willReturn(UserBalance(id = 7L, user = someone, availableAmount = BigDecimal("1000")))
        given(userBalanceRepository.saveAndFlush(nn(any(UserBalance::class.java)))).willAnswer { it.arguments[0] }

        service().leave(someone, tournament.id)
    }

    private fun releasedTotal(): BigDecimal {
        val rows = ArgumentCaptor.forClass(BalanceTransaction::class.java)

        verify(ledger, atLeast(0)).save(nn(rows.capture()))

        return rows.allValues
            .filter { it.type == BalanceTxType.GAME_RESERVE_RELEASE }
            .fold(BigDecimal.ZERO) { acc, row -> acc.add(row.amount) }
    }

    private fun hold(amount: String) =
        BalanceTransaction(
            user = someone,
            type = BalanceTxType.GAME_RESERVE,
            amount = BigDecimal(amount).negate(),
            balanceAfter = BigDecimal.ZERO,
            referenceType = MoneyService.REF_TOURNAMENT,
            referenceId = tournament.id,
        )

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
