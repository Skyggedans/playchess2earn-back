package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.TournamentSponsorSettledEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Optional

/**
 * Who gets charged what when a brand paid for the prizes.
 *
 * `entriesFor` is the function that decides this, and it is where a silent
 * double charge would live: the brand's contribution is *added* to whatever the
 * funder is already down for, because the funder may be the organizer.
 *
 * The stranded-escrow case is here too. Before this change a FREE tournament
 * with a boost escrowed the money at create and then early-returned out of
 * settlement without ever releasing it — stamping `paidAt` on players who were
 * never paid on the way past.
 */
class TournamentSponsorSettlementTest {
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

    // ---- what each party is charged ------------------------------------

    @Test
    fun theBrandIsChargedOnlyTheBoostThatReachedAFilledPlace() {
        val sponsored = sponsoredFunded()
        val ranked = field(2)

        // Three paying places, only two filled: 250 + 150 of the 500 was won.
        assertThat(service.sponsorPaidFor(sponsored, ranked)).isEqualByComparingTo("400.00")
    }

    @Test
    fun anUnfilledPlaceLeavesTheBrandsBoostUnspent() {
        val sponsored = sponsoredFunded()

        assertThat(service.sponsorPaidFor(sponsored, field(1))).isEqualByComparingTo("250.00")
        assertThat(service.sponsorPaidFor(sponsored, emptyList())).isEqualByComparingTo("0.00")
    }

    @Test
    fun theOrganizerIsChargedTheBaseAndTheBrandItsBoost() {
        val sponsored = sponsoredFunded()
        val ranked = field(3)
        val totalPaid = service.payoutsFor(sponsored, ranked).fold(BigDecimal.ZERO) { a, p -> a.add(p.amount) }

        val entries = service.entriesFor(sponsored, ranked, totalPaid)

        // 850 of fund + 500 of boost was advertised; the whole ladder filled.
        assertThat(entries[ORGANIZER_ID]).isEqualByComparingTo("850.00")
        assertThat(entries[FUNDER_ID]).isEqualByComparingTo("500.00")
    }

    @Test
    fun anOrganizerWhoIsAlsoTheBillingMemberIsChargedOnceForBoth() {
        // The hazard this test exists for: `entriesFor` must ADD the boost to
        // what the organizer already owes, never overwrite it. Overwriting
        // would leave the fund uncharged; a separate entry would double-count.
        val sponsored = sponsoredFunded(funderUserId = ORGANIZER_ID)
        val ranked = field(3)
        val totalPaid = service.payoutsFor(sponsored, ranked).fold(BigDecimal.ZERO) { a, p -> a.add(p.amount) }

        val entries = service.entriesFor(sponsored, ranked, totalPaid)

        assertThat(entries).hasSize(1)
        assertThat(entries[ORGANIZER_ID]).isEqualByComparingTo("1350.00")
    }

    @Test
    fun aPaidEntryEventChargesThePlayersAndTheBrandSeparately() {
        val sponsored =
            tournament(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("10"),
                rakeBps = 0,
                sponsorAmount = BigDecimal("300"),
                sponsorSplit = "300",
            )
        val ranked = field(2).map { it.copyWithEntryPaid(BigDecimal("10")) }
        val totalPaid = service.payoutsFor(sponsored, ranked).fold(BigDecimal.ZERO) { a, p -> a.add(p.amount) }

        val entries = service.entriesFor(sponsored, ranked, totalPaid)

        assertThat(entries[1L]).isEqualByComparingTo("10.00")
        assertThat(entries[2L]).isEqualByComparingTo("10.00")
        assertThat(entries[FUNDER_ID]).isEqualByComparingTo("300.00")
        assertThat(entries).doesNotContainKey(ORGANIZER_ID)
    }

    @Test
    fun aFreeEventWithABoostChargesNobodyButTheBrand() {
        val free = tournament(sponsorAmount = BigDecimal("300"), sponsorSplit = "200,100")
        val ranked = field(2)
        val totalPaid = service.payoutsFor(free, ranked).fold(BigDecimal.ZERO) { a, p -> a.add(p.amount) }

        val entries = service.entriesFor(free, ranked, totalPaid)

        assertThat(entries).hasSize(1)
        assertThat(entries[FUNDER_ID]).isEqualByComparingTo("300.00")
    }

    @Test
    fun anUnsponsoredEventChargesExactlyWhatItAlwaysDid() {
        val funded =
            tournament(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = BigDecimal("850"),
                prizeFundSplit = "500,250,100",
            )
        val ranked = field(3)
        val totalPaid = service.payoutsFor(funded, ranked).fold(BigDecimal.ZERO) { a, p -> a.add(p.amount) }

        val entries = service.entriesFor(funded, ranked, totalPaid)

        assertThat(entries).hasSize(1)
        assertThat(entries[ORGANIZER_ID]).isEqualByComparingTo("850.00")
    }

    // ---- what actually moves -------------------------------------------

    @Test
    fun theBrandsLegIsLabelledAsSponsorshipRatherThanALostTournament() {
        val sponsored = sponsoredFunded()
        settle(sponsored, field(3))

        val types = settlePotTypes()

        assertThat(types[FUNDER_ID]).isEqualTo(BalanceTxType.SPONSORSHIP_SPEND)
        assertThat(types).doesNotContainKey(ORGANIZER_ID)
    }

    @Test
    fun anOrganizerWhoIsAlsoTheBrandGetsNoOverrideBecauseOneRowCannotCarryTwoTypes() {
        val sponsored = sponsoredFunded(funderUserId = ORGANIZER_ID)
        settle(sponsored, field(3))

        assertThat(settlePotTypes()).isEmpty()
    }

    @Test
    fun aFreeTournamentWithABoostSettlesInsteadOfStrandingTheEscrow() {
        // The regression. Money was escrowed at create for any prize model, but
        // settlement early-returned on !hasMoney and never released it — with
        // settled_at stamped, so no sweep would ever pick it up again.
        val free = tournament(sponsorAmount = BigDecimal("300"), sponsorSplit = "200,100")

        settle(free, field(2))

        assertThat(settled()).isTrue()
    }

    @Test
    fun aCancelledSponsoredEventGivesTheBrandItsMoneyBack() {
        val free = tournament(sponsorAmount = BigDecimal("300"), sponsorSplit = "200,100")

        settle(free.copy(status = TournamentStatus.CANCELED), emptyList())

        assertThat(cancelledReserves()).containsExactly(TOURNAMENT_ID)
    }

    @Test
    fun aFreeTournamentWithNoBrandStillTouchesNoMoneyAtAll() {
        settle(tournament(), field(4))

        assertThat(cancelledReserves()).isEmpty()
        assertThat(settled()).isFalse()
    }

    @Test
    fun aPlayerIsMarkedPaidIfAndOnlyIfMoneyActuallyMoved() {
        // The other half of the stranded-escrow bug: `paidAt` was stamped on
        // every ranked player *before* the early return, so a boosted free
        // event told its winners they had been paid a prize that never moved.
        settle(tournament(sponsorAmount = BigDecimal("300"), sponsorSplit = "200,100"), field(2))

        val paid = capturePlayers()

        assertThat(settled()).isTrue()
        assertThat(paid.map { it.prize }).containsExactly(BigDecimal("200.00"), BigDecimal("100.00"))
        assertThat(paid).allSatisfy({ assertThat(it.paidAt).isNotNull() })
    }

    @Test
    fun aFreeEventWithNoBrandMarksNobodyPaidBecauseNothingMoved() {
        settle(tournament(), field(3))

        val saved = capturePlayers()

        assertThat(settled()).isFalse()
        assertThat(saved).isNotEmpty()
        assertThat(saved).allSatisfy({ assertThat(it.paidAt).isNull() })
        assertThat(saved).allSatisfy({ assertThat(it.prize).isEqualByComparingTo("0.00") })
        // Placements are still recorded — the standings show where each player came.
        assertThat(saved.map { it.place }).containsExactly(1, 2, 3)
    }

    @Test
    fun theBrandLearnsWhatBecameOfEveryPennyItPromised() {
        val sponsored = sponsoredFunded()

        settle(sponsored, field(2))

        val event = sponsorEvents().single()

        assertThat(event.sponsorId).isEqualTo(SPONSOR_ID)
        assertThat(event.funderUserId).isEqualTo(FUNDER_ID)
        assertThat(event.boostPromised).isEqualByComparingTo("500.00")
        assertThat(event.boostPaid).isEqualByComparingTo("400.00")
        assertThat(event.boostRefunded).isEqualByComparingTo("100.00")
        // The invariant a reconciliation depends on.
        assertThat(event.boostPaid.add(event.boostRefunded)).isEqualByComparingTo(event.boostPromised)
    }

    @Test
    fun a_cancelled_sponsored_event_reports_the_whole_contribution_as_returned() {
        val sponsored = sponsoredFunded()

        settle(sponsored.copy(status = TournamentStatus.CANCELED), emptyList())

        val event = sponsorEvents().single()

        assertThat(event.boostPaid).isEqualByComparingTo("0.00")
        assertThat(event.boostRefunded).isEqualByComparingTo("500.00")
    }

    @Test
    fun anEventWithNoBrandTellsNobodyAnything() {
        settle(
            tournament(prizeModel = TournamentPrizeModel.FUNDED, prizeFund = BigDecimal("100"), prizeFundSplit = "100"),
            field(1),
        )

        assertThat(sponsorEvents()).isEmpty()
    }

    // ---- harness --------------------------------------------------------

    /**
     * Recorded invocations are read back directly rather than through argument
     * matchers. `settlePot` takes seven parameters, one of them a defaulted
     * map, and a half-built matcher stack in one test leaks into the next as an
     * unrelated failure somewhere else entirely. Reading the invocation list
     * costs nothing and cannot leak.
     */
    private fun callsTo(name: String): List<org.mockito.invocation.Invocation> =
        org.mockito.Mockito
            .mockingDetails(moneyService)
            .invocations
            .filter { it.method.name == name }

    private fun settle(tournament: Tournament, ranked: List<TournamentPlayer>) {
        given(tournamentRepository.findById(TOURNAMENT_ID)).willReturn(Optional.of(tournament))
        given(playerRepository.findRanked(nn(org.mockito.ArgumentMatchers.anyString()), nn(any(Pageable::class.java))))
            .willReturn(PageImpl(ranked))
        given(playerRepository.save(nn(any(TournamentPlayer::class.java)))).willAnswer { it.arguments[0] }
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        service.settle(TOURNAMENT_ID)
    }

    @Suppress("UNCHECKED_CAST")
    private fun settlePotTypes(): Map<Long, BalanceTxType> =
        callsTo("settlePot").single().arguments[6] as Map<Long, BalanceTxType>

    private fun settled(): Boolean = callsTo("settlePot").isNotEmpty()

    private fun cancelledReserves(): List<String> =
        callsTo("cancelReserve").map { it.arguments[1] as String }

    private fun capturePlayers(): List<TournamentPlayer> =
        org.mockito.Mockito
            .mockingDetails(playerRepository)
            .invocations
            .filter { it.method.name == "save" }
            .map { it.arguments[0] as TournamentPlayer }

    private fun sponsorEvents(): List<TournamentSponsorSettledEvent> =
        org.mockito.Mockito
            .mockingDetails(eventPublisher)
            .invocations
            .filter { it.method.name == "publishEvent" }
            .mapNotNull { it.arguments[0] as? TournamentSponsorSettledEvent }

    private fun sponsoredFunded(funderUserId: Long = FUNDER_ID) =
        tournament(
            prizeModel = TournamentPrizeModel.FUNDED,
            prizeFund = BigDecimal("850"),
            prizeFundSplit = "500,250,100",
            sponsorAmount = BigDecimal("500"),
            sponsorSplit = "250,150,100",
            funderUserId = funderUserId,
        )

    private fun tournament(
        prizeModel: TournamentPrizeModel = TournamentPrizeModel.FREE,
        entryFee: BigDecimal = BigDecimal.ZERO,
        rakeBps: Int = 0,
        prizeFund: BigDecimal = BigDecimal.ZERO,
        prizeFundSplit: String? = null,
        sponsorAmount: BigDecimal = BigDecimal.ZERO,
        sponsorSplit: String? = null,
        funderUserId: Long = FUNDER_ID,
    ): Tournament {
        val now = Instant.parse("2026-08-03T18:00:00Z")
        val sponsored = sponsorAmount > BigDecimal.ZERO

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
            rakeBps = rakeBps,
            prizeFund = prizeFund,
            prizeFundSplit = prizeFundSplit,
            sponsorId = SPONSOR_ID.takeIf { sponsored },
            sponsorSlug = "nordwing".takeIf { sponsored },
            sponsorFunderUserId = funderUserId.takeIf { sponsored },
            sponsorName = "NORDWING".takeIf { sponsored },
            sponsorAmount = sponsorAmount,
            sponsorSplit = sponsorSplit,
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

    private fun TournamentPlayer.copyWithEntryPaid(amount: BigDecimal) =
        TournamentPlayer(
            id = id,
            tournament = tournament,
            user = user,
            points = points,
            entryPaid = amount,
        )

    private fun user(id: Long) =
        User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun <T> any(type: Class<T>): T = nn(org.mockito.ArgumentMatchers.any(type))

    private companion object {
        const val TOURNAMENT_ID = "tourney000001"
        const val ORGANIZER_ID = 99L
        const val FUNDER_ID = 77L
        const val SPONSOR_ID = 12L
    }
}
