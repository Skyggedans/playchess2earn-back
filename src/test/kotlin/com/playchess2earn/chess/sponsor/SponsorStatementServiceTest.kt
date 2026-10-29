package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.SponsorStatementRowDto
import com.playchess2earn.chess.tournament.SponsorLedgerLeg
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.util.Date
import javax.sql.DataSource

/**
 * A brand's money statement (EG-610), read off ledger rows written the way the
 * campaign, mission and tournament paths write them, against Postgres.
 *
 * Every kind is one ledger row of the payer's, mapped 1:1, so the statement
 * sums to what the payer's balance moved. The rows are selected per leg —
 * (reference, payer) — because reserves and releases are shared: the player
 * paid by a mission and the winner of a boosted event move money under the
 * same references, and none of it is the brand's.
 *
 * The tournament side is a stand-in answering from [eventLegs]; its own query
 * is `TournamentSponsorLedgerLegsTest`'s.
 */
class SponsorStatementServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var members: SponsorMemberRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var campaignEvents: SponsorCampaignEventRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var transactions: BalanceTransactionRepository

    @Autowired private lateinit var dataSource: DataSource

    private val tournamentQueryService = mock(TournamentQueryService::class.java)

    /** The brand's funded events, as the tournament side would answer for them. */
    private val eventLegs = mutableListOf<SponsorLedgerLeg>()

    /** The event ids each call asked about; null for "all of the brand's". */
    private val askedIds = mutableListOf<Collection<String>?>()

    private lateinit var money: MoneyService
    private lateinit var service: SponsorStatementService
    private lateinit var owner: User
    private lateinit var analyst: User
    private lateinit var stranger: User
    private lateinit var player: User
    private lateinit var winner: User
    private lateinit var brand: Sponsor
    private lateinit var spring: SponsorCampaign

    @BeforeEach
    fun setUp() {
        transactions.deleteAll()

        owner = users.save(user("eg610owner"))
        analyst = users.save(user("eg610analyst"))
        stranger = users.save(user("eg610stranger"))
        player = users.save(user("eg610player"))
        winner = users.save(user("eg610winner"))

        balances.save(UserBalance(user = owner, availableAmount = OPENING))
        balances.save(UserBalance(user = player))
        balances.save(UserBalance(user = winner))

        brand = sponsors.save(Sponsor(slug = "eg610-nordwing", name = "Nordwing", status = SponsorStatus.VERIFIED))
        members.save(SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER, isBilling = true, acceptedAt = Date()))
        members.save(SponsorMember(sponsor = brand, user = analyst, role = SponsorRole.ANALYST, acceptedAt = Date()))

        spring = liveCampaign(brand, "Spring cup")

        given(tournamentQueryService.sponsorLedgerLegs(anyLong(), any())).willAnswer { call ->
            val sponsorId = call.getArgument<Long>(0)
            val ids = call.getArgument<Collection<String>?>(1)

            askedIds += ids?.toList()

            if (sponsorId != brand.id) {
                emptyList()
            } else {
                eventLegs.filter { ids == null || it.tournamentId in ids }
            }
        }

        money = MoneyService(balances, transactions, MoneyProperties(enforce = true))
        service =
            SponsorStatementService(
                guard = SponsorGuard(sponsors, members),
                campaignRepository = campaigns,
                campaignEventRepository = campaignEvents,
                tournamentQueryService = tournamentQueryService,
                moneyService = money,
            )
    }

    @Test
    fun `a launch reads as one campaign hold of the fee and the mission budget together`() {
        launch(spring)

        val row = statement().single()

        assertThat(row.kind).isEqualTo("CAMPAIGN_RESERVED")
        assertThat(row.amount).isEqualByComparingTo("-60.00")
        assertThat(row.campaignId).isEqualTo(spring.id)
        assertThat(row.campaignName).isEqualTo("Spring cup")
        assertThat(row.tournamentId).isNull()
        assertThat(row.tournamentName).isNull()
        assertThat(row.payer).isEqualTo("eg610owner")
        assertThat(row.mixed).isFalse()
    }

    @Test
    fun `a mission payout reads as a release from the hold and a reward paid, naming the campaign and never the player's side`() {
        launch(spring)
        payMission(spring, "5.00")

        val rows = statement()

        assertThat(rows.map { it.kind to it.amount.toPlainString() })
            .containsExactly("MISSION_PAID" to "-5.00", "CAMPAIGN_RELEASED" to "5.00", "CAMPAIGN_RESERVED" to "-60.00")
        assertThat(rows).allSatisfy({
            assertThat(it.payer).isEqualTo("eg610owner")
            assertThat(it.campaignName).isEqualTo("Spring cup")
        })
    }

    @Test
    fun `the close reads as the rest of the hold released and the platform fee charged`() {
        launch(spring)
        payMission(spring, "5.00")
        close(spring, due = "1.50")

        assertThat(statement().map { it.kind to it.amount.toPlainString() })
            .containsExactly(
                "FEE_CHARGED" to "-1.50",
                "CAMPAIGN_RELEASED" to "55.00",
                "MISSION_PAID" to "-5.00",
                "CAMPAIGN_RELEASED" to "5.00",
                "CAMPAIGN_RESERVED" to "-60.00",
            )
    }

    @Test
    fun `an event's boost reads as held, released at settlement and paid to its winners, under the event and its campaign`() {
        fundEvent("eg610t1", "Spring Open", boost = "100.00", campaign = spring)
        settleEvent("eg610t1", paid = "70.00")

        val rows = statement()

        assertThat(rows.map { it.kind to it.amount.toPlainString() })
            .containsExactly("BOOST_PAID" to "-70.00", "BOOST_RELEASED" to "100.00", "BOOST_ESCROWED" to "-100.00")
        assertThat(rows).allSatisfy({
            assertThat(it.tournamentId).isEqualTo("eg610t1")
            assertThat(it.tournamentName).isEqualTo("Spring Open")
            assertThat(it.campaignId).isEqualTo(spring.id)
            assertThat(it.campaignName).isEqualTo("Spring cup")
            assertThat(it.payer).isEqualTo("eg610owner")
            assertThat(it.mixed).isFalse()
        })
    }

    @Test
    fun `a cancelled event reads as the boost held and released, nothing paid`() {
        fundEvent("eg610t1", "Spring Open", boost = "100.00", campaign = spring)
        money.cancelReserve(MoneyService.REF_TOURNAMENT, "eg610t1")

        assertThat(statement().map { it.kind to it.amount.toPlainString() })
            .containsExactly("BOOST_RELEASED" to "100.00", "BOOST_ESCROWED" to "-100.00")
    }

    @Test
    fun `a funder who also put up the event's fund is charged a tournament loss, which reads as the boost paid and is flagged mixed`() {
        // The billing member organized this event with a fund of their own:
        // one escrow holds both, and the charge cannot carry two labels.
        money.reserve(owner, MoneyService.REF_TOURNAMENT, "eg610t2", BigDecimal("20.00"))
        fundEvent("eg610t2", "Own Open", boost = "100.00", campaign = null, mixed = true)
        money.settlePot(
            referenceType = MoneyService.REF_TOURNAMENT,
            referenceId = "eg610t2",
            entries = mapOf(owner.id!! to BigDecimal("90.00")),
            payouts = mapOf(winner.id!! to BigDecimal("90.00")),
            winType = BalanceTxType.TOURNAMENT_WIN,
            lossType = BalanceTxType.TOURNAMENT_LOSS,
        )

        val rows = statement()

        assertThat(rows.map { it.kind to it.amount.toPlainString() })
            .containsExactly(
                "BOOST_PAID" to "-90.00",
                "BOOST_RELEASED" to "120.00",
                "BOOST_ESCROWED" to "-100.00",
                "BOOST_ESCROWED" to "-20.00",
            )
        assertThat(rows).allSatisfy({ assertThat(it.mixed).isTrue() })
    }

    @Test
    fun `one campaign's statement holds its own hold and its attached events, and nothing of another campaign or a loose event`() {
        val autumn = liveCampaign(brand, "Autumn cup")

        launch(spring)
        launch(autumn)
        fundEvent("eg610t1", "Spring Open", boost = "100.00", campaign = spring)
        fundEvent("eg610t3", "Autumn Open", boost = "40.00", campaign = autumn)
        fundEvent("eg610t4", "Loose Open", boost = "25.00", campaign = null)

        val rows = statement(campaignId = spring.id)

        assertThat(rows.map { it.kind to (it.tournamentId ?: "campaign ${it.campaignName}") })
            .containsExactly("BOOST_ESCROWED" to "eg610t1", "CAMPAIGN_RESERVED" to "campaign Spring cup")
        assertThat(rows).allSatisfy({ assertThat(it.campaignId).isEqualTo(spring.id) })
        assertThat(askedIds.last()).containsExactly("eg610t1")
    }

    @Test
    fun `the whole statement holds every campaign and every funded event, a loose event naming no campaign`() {
        val autumn = liveCampaign(brand, "Autumn cup")

        launch(spring)
        launch(autumn)
        fundEvent("eg610t3", "Autumn Open", boost = "40.00", campaign = autumn)
        fundEvent("eg610t4", "Loose Open", boost = "25.00", campaign = null)

        val rows = statement()

        assertThat(rows.map { it.amount.toPlainString() to it.campaignName })
            .containsExactly("-25.00" to null, "-40.00" to "Autumn cup", "-60.00" to "Autumn cup", "-60.00" to "Spring cup")
        assertThat(rows.single { it.tournamentId == "eg610t3" }.campaignId).isEqualTo(autumn.id)
        assertThat(askedIds.last()).isNull()
    }

    @Test
    fun `the statement sums to exactly what the payer's balance moved`() {
        launch(spring)
        payMission(spring, "5.00")
        payMission(spring, "7.25")
        fundEvent("eg610t1", "Spring Open", boost = "100.00", campaign = spring)
        settleEvent("eg610t1", paid = "70.00")
        close(spring, due = "11.50")

        val total = statement().fold(BigDecimal.ZERO) { sum, row -> sum.add(row.amount) }
        val ledger = transactions.findAllByUserIdOrderByCreatedAtDesc(owner.id!!).fold(BigDecimal.ZERO) { sum, row -> sum.add(row.amount) }
        val balance = balances.findByUserIdAndCurrency(owner.id!!, "USD")!!

        assertThat(total).isEqualByComparingTo(ledger)
        assertThat(total).isEqualByComparingTo(balance.availableAmount.subtract(OPENING))
        assertThat(balance.pendingAmount).isEqualByComparingTo("0.00")
    }

    @Test
    fun `a page says whether another one follows, and its size is held between 1 and 100`() {
        launch(spring)
        payMission(spring, "5.00")

        val first = service.statement(brand.slug, owner.id!!, null, null, 2)
        val second = service.statement(brand.slug, owner.id!!, null, first.nextCursor, 2)

        assertThat(first.items.map { it.kind }).containsExactly("MISSION_PAID", "CAMPAIGN_RELEASED")
        assertThat(first.hasMore).isTrue()
        assertThat(second.items.map { it.kind }).containsExactly("CAMPAIGN_RESERVED")
        assertThat(second.hasMore).isFalse()
        assertThat(second.nextCursor).isNull()
        assertThat(service.statement(brand.slug, owner.id!!, null, null, 0).size).isEqualTo(1)
        assertThat(service.statement(brand.slug, owner.id!!, null, null, 1_000).size).isEqualTo(100)
    }

    @Test
    fun `a movement written while the reader is on page one neither repeats a row already seen nor hides one`() {
        launch(spring)
        payMission(spring, "5.00")
        payMission(spring, "6.00")

        val all = statement()

        assertThat(all).hasSize(5)

        val first = service.statement(brand.slug, owner.id!!, null, null, 2)

        assertThat(first.items).containsExactlyElementsOf(all.take(2))
        assertThat(first.hasMore).isTrue()

        // The ledger does not hold still while somebody reads it: an offset
        // counted from the top of a list that just grew serves the row before
        // the cursor a second time, and a list that shrank skips one.
        payMission(spring, "7.00")

        val second = service.statement(brand.slug, owner.id!!, null, first.nextCursor, 2)

        assertThat(second.items).containsExactlyElementsOf(all.drop(2).take(2))
        assertThat(second.hasMore).isTrue()
    }

    @Test
    fun `two movements identical to the millisecond are both on the statement, and the cursor steps past exactly one`() {
        launch(spring)

        // Two rows handed the same instant, so only the id tells them apart —
        // which is why the cursor is a pair and not a timestamp on its own.
        //
        // The timestamp comes from the JVM, not from the database's `now()`:
        // `created_at` is written through the driver in this machine's zone,
        // and a container running in UTC would stamp these an hour behind the
        // rows Hibernate wrote, putting them in the wrong place in the order.
        val shared = Timestamp.from(Instant.now().plusSeconds(60))

        JdbcTemplate(dataSource).update(
            """
            insert into balance_transactions
                (id, user_id, currency, type, amount, balance_after, reference_type, reference_id, created_at, updated_at)
            select 910000000 + g, ?, 'USD', 'GAME_RESERVE_RELEASE', 2.00, 0, 'Sponsorship', ?, ?, now()
            from generate_series(1, 2) g
            """.trimIndent(),
            owner.id,
            spring.id.toString(),
            shared,
        )

        val page = service.statement(brand.slug, owner.id!!, null, null, 1)

        assertThat(page.items.single().id).isEqualTo(910000002L)

        val next = service.statement(brand.slug, owner.id!!, null, page.nextCursor, 1)

        assertThat(next.items.single().id).isEqualTo(910000001L)
    }

    @Test
    fun `an export that hits the ceiling says where it stopped instead of looking complete`() {
        launch(spring)

        JdbcTemplate(dataSource).update(
            """
            insert into balance_transactions
                (id, user_id, currency, type, amount, balance_after, reference_type, reference_id, created_at, updated_at)
            select 900000000 + g, ?, 'USD', 'GAME_RESERVE_RELEASE', 0.01, 0, 'Sponsorship', ?,
                   now() - g * interval '1 second' - interval '1 day', now()
            from generate_series(1, 5001) g
            """.trimIndent(),
            owner.id,
            spring.id.toString(),
        )

        val export = service.export(brand.slug, owner.id!!, null)

        assertThat(export.rows).hasSize(5_000)
        assertThat(export.truncatedAt).isEqualTo(Instant.ofEpochMilli(export.rows.last().at))
    }

    @Test
    fun `an export that fits says nothing about a ceiling it never reached`() {
        launch(spring)

        val export = service.export(brand.slug, owner.id!!, null)

        assertThat(export.rows.map { it.kind }).containsExactly("CAMPAIGN_RESERVED")
        assertThat(export.truncatedAt).isNull()
    }

    @Test
    fun `a cursor that is not one is refused, rather than quietly handing back the first page again`() {
        launch(spring)

        assertThatThrownBy { service.statement(brand.slug, owner.id!!, null, "not-a-cursor", 2) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST) }
    }

    @Test
    fun `a draft that was never launched has moved nothing`() {
        liveCampaign(brand, "Draft cup", launched = false)

        assertThat(statement()).isEmpty()
    }

    @Test
    fun `an analyst may read the statement`() {
        launch(spring)

        assertThat(service.statement(brand.slug, analyst.id!!, null, null, 50).items.map { it.kind })
            .containsExactly("CAMPAIGN_RESERVED")
        assertThat(service.export(brand.slug, analyst.id!!, null).rows.map { it.kind }).containsExactly("CAMPAIGN_RESERVED")
    }

    @Test
    fun `somebody who is not on the brand may not read it, nor export it`() {
        launch(spring)

        assertThatThrownBy { service.statement(brand.slug, stranger.id!!, null, null, 50) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN) }
        assertThatThrownBy { service.export(brand.slug, stranger.id!!, null) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN) }
    }

    @Test
    fun `another brand's campaign is not found`() {
        val other = sponsors.save(Sponsor(slug = "eg610-other", name = "Other", status = SponsorStatus.VERIFIED))
        val theirs = liveCampaign(other, "Their cup")

        assertThatThrownBy { service.statement(brand.slug, owner.id!!, theirs.id, null, 50) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND) }
        assertThatThrownBy { service.export(brand.slug, owner.id!!, theirs.id) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND) }
    }

    private fun statement(campaignId: Long? = null): List<SponsorStatementRowDto> =
        service.statement(brand.slug, owner.id!!, campaignId, null, 100).items

    /** A campaign with a ◎10 fee and a ◎50 mission budget, funded by the owner unless it never launched. */
    private fun liveCampaign(
        sponsor: Sponsor,
        name: String,
        launched: Boolean = true,
    ): SponsorCampaign =
        campaigns.save(
            SponsorCampaign(
                sponsor = sponsor,
                name = name,
                status = if (launched) SponsorCampaignStatus.LIVE else SponsorCampaignStatus.DRAFT,
                feeAmount = BigDecimal("10.00"),
                missionBudget = BigDecimal("50.00"),
                fundedByUserId = if (launched) owner.id else null,
                fundedAt = if (launched) Date() else null,
            ),
        )

    /** What `SponsorCampaignService.launch` holds: the fee and the mission budget, in one reserve. */
    private fun launch(campaign: SponsorCampaign) =
        money.reserve(owner, MoneyService.REF_SPONSORSHIP, campaign.id.toString(), campaign.feeAmount.add(campaign.missionBudget))

    /** What `MissionService` pays a claim with. */
    private fun payMission(
        campaign: SponsorCampaign,
        amount: String,
    ) {
        val paid =
            money.payFromReserve(
                holderUserId = owner.id!!,
                referenceType = MoneyService.REF_SPONSORSHIP,
                referenceId = campaign.id.toString(),
                toUser = player,
                amount = BigDecimal(amount),
                debitType = BalanceTxType.SPONSORSHIP_SPEND,
                creditType = BalanceTxType.MISSION_REWARD,
            )

        assertThat(paid).isTrue()
    }

    /** What `SponsorCampaignService.settle` books at close. */
    private fun close(
        campaign: SponsorCampaign,
        due: String,
    ) = money.settlePot(
        referenceType = MoneyService.REF_SPONSORSHIP,
        referenceId = campaign.id.toString(),
        entries = mapOf(owner.id!! to BigDecimal(due)),
        payouts = emptyMap(),
        winType = BalanceTxType.SPONSORSHIP_FEE,
        lossType = BalanceTxType.SPONSORSHIP_FEE,
    )

    /** A brand event: its boost escrowed on the owner at create, attached to [campaign] when there is one. */
    private fun fundEvent(
        tournamentId: String,
        name: String,
        boost: String,
        campaign: SponsorCampaign?,
        mixed: Boolean = false,
    ) {
        campaign?.let {
            campaignEvents.save(
                SponsorCampaignEvent(campaign = it, tournamentId = tournamentId, boost = BigDecimal(boost), escrowedAt = Date()),
            )
        }
        eventLegs += SponsorLedgerLeg(tournamentId, name, owner.id!!, mixed)
        money.reserve(owner, MoneyService.REF_TOURNAMENT, tournamentId, BigDecimal(boost))
    }

    /** What `TournamentSettlementService` books when only the brand's boost was won: the funder's row relabelled. */
    private fun settleEvent(
        tournamentId: String,
        paid: String,
    ) = money.settlePot(
        referenceType = MoneyService.REF_TOURNAMENT,
        referenceId = tournamentId,
        entries = mapOf(owner.id!! to BigDecimal(paid)),
        payouts = mapOf(winner.id!! to BigDecimal(paid)),
        winType = BalanceTxType.TOURNAMENT_WIN,
        lossType = BalanceTxType.TOURNAMENT_LOSS,
        types = mapOf(owner.id!! to BalanceTxType.SPONSORSHIP_SPEND),
    )

    private fun user(nickname: String) = User(email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    private companion object {
        val OPENING = BigDecimal("1000.00")
    }
}
