package com.playchess2earn.chess.sponsor

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.tournament.EventClass
import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.tournament.TournamentStatus
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignUpdateDto
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.BDDMockito.given
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verify
import org.mockito.invocation.Invocation
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * A campaign's life, and what escrow does at each step.
 *
 * The rules worth pinning are the ones a brand would notice on a statement:
 * nothing is held for a draft, the fee is held on the budget when it goes live,
 * and what is finally charged is the fee on what was **committed** — so
 * budgeting generously and committing carefully is not the expensive option.
 */
class SponsorCampaignServiceTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var campaignEvents: FakeSponsorCampaignEventRepository
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var settlements: FakeSponsorSettlementRepository
    private lateinit var audit: FakeSponsorAuditEventRepository
    private lateinit var money: MoneyService
    private lateinit var tournaments: TournamentQueryService
    private lateinit var service: SponsorCampaignService
    private val missionService = mock(MissionService::class.java)

    /** Moved by hand, so a term can run out inside a test. */
    private val clock = MutableClock(Instant.parse("2026-10-16T12:00:00Z"))

    private val owner = testUser(1, "m.lindqvist")
    private val analyst = testUser(2, "j.berg")

    private lateinit var brand: Sponsor

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        campaignEvents = FakeSponsorCampaignEventRepository()
        campaigns = FakeSponsorCampaignRepository(campaignEvents)
        missions = FakeSponsorMissionRepository()
        settlements = FakeSponsorSettlementRepository()
        audit = FakeSponsorAuditEventRepository()
        // Answers every boolean true so `hasMoneyOnBalance` does not refuse by
        // default, and records everything for the assertions below. Stubbing it
        // with matchers instead would leave a half-built matcher stack behind
        // on any test that throws — the reason `TournamentSponsorSettlementTest`
        // reads invocations back rather than matching them.
        tournaments = mock(TournamentQueryService::class.java)

        money = mock(MoneyService::class.java) { invocation ->
            if (invocation.method.returnType == Boolean::class.javaPrimitiveType) true else null
        }

        brand = sponsors.save(
            Sponsor(
                slug = "nordwing",
                name = "NORDWING",
                status = SponsorStatus.VERIFIED,
            ),
        )

        members.save(
            SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER, isBilling = true),
        )

        members.save(
            SponsorMember(sponsor = brand, user = analyst, role = SponsorRole.ANALYST),
        )

        service = build()
    }

    private fun build(isMoneyOn: Boolean = true) = SponsorCampaignService(
        sponsorRepository = sponsors,
        campaignRepository = campaigns,
        campaignEventRepository = campaignEvents,
        missionRepository = missions,
        // A campaign with no missions is the shape every test here cares about;
        // the mission service's own behaviour is proved in MissionServiceTest.
        missionService = missionService,
        quizService = mock(SponsorQuizService::class.java),
        memberRepository = members,
        settlementRepository = settlements,
        auditRepository = audit,
        moneyService = money,
        guard = SponsorGuard(sponsors, members),
        gates = SponsorGates(missions, campaignEvents, tournaments),
        mapper = SponsorMapper(),
        // Unstubbed by default: Mockito answers an empty list, which is exactly
        // "this campaign's events have no tournaments to show" — the shape every
        // test here except the enrichment ones cares about.
        tournamentQueryService = tournaments,
        properties = SponsorProperties(enforce = isMoneyOn, platformFeeBps = 1000),
        moneyProperties = MoneyProperties(enforce = isMoneyOn),
        clock = clock,
    )

    private fun draft(budget: String = "20000") = service.create(
        "nordwing",
        owner.id!!,
        SponsorCampaignCreateDto(name = "Spring arenas", prizeBoostBudget = BigDecimal(budget)),
    )

    @Test
    fun `a draft is priced but nothing is held for it`() {
        val campaign = draft()

        assertThat(campaign.status).isEqualTo("DRAFT")
        assertThat(campaign.prizeBoostBudget).isEqualByComparingTo("20000.00")
        assertThat(campaign.feeAmount).isEqualByComparingTo("2000.00")
        assertThat(campaign.remainingBudget).isEqualByComparingTo("20000.00")
        assertThat(campaign.editable).isTrue()

        assertThat(callsTo("reserve")).isEmpty()
    }

    @Test
    fun `a role that cannot spend cannot write a spending plan either`() {
        assertThatThrownBy {
            service.create(
                "nordwing",
                analyst.id!!,
                SponsorCampaignCreateDto(name = "Spring arenas", prizeBoostBudget = BigDecimal("100")),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("does not allow this")
    }

    @Test
    fun `launching holds the fee on the budget against whoever is billing now`() {
        val campaign = service.launch("nordwing", owner.id!!, draft().id)

        assertThat(campaign.status).isEqualTo("LIVE")
        assertThat(campaign.fundedAt).isNotNull()
        assertThat(campaign.editable).isFalse()

        val held = callsTo("reserve").single().arguments

        assertThat(held[0]).isEqualTo(owner)
        assertThat(held[1]).isEqualTo(MoneyService.REF_SPONSORSHIP)
        assertThat(held[2]).isEqualTo(campaign.id.toString())
        assertThat(held[3] as BigDecimal).isEqualByComparingTo("2000.00")
    }

    @Test
    fun `a launched campaign can no longer be edited`() {
        val id = draft().id

        service.launch("nordwing", owner.id!!, id)

        assertThatThrownBy {
            service.update(
                "nordwing",
                owner.id!!,
                id,
                SponsorCampaignUpdateDto(name = "Renamed", prizeBoostBudget = BigDecimal("100")),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("cannot be edited")
    }

    @Test
    fun `a campaign with no budget has nothing to launch`() {
        assertThatThrownBy {
            service.launch("nordwing", owner.id!!, draft(budget = "0").id)
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("needs a budget")
    }

    @Test
    fun `a brand nobody is billing cannot launch one`() {
        members.all().filter { it.isBilling }.forEach { members.save(it.copy(isBilling = false)) }

        assertThatThrownBy {
            service.launch("nordwing", owner.id!!, draft().id)
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Nobody is set to be billed")
    }

    @Test
    fun `events attach while budget remains and are refused past it`() {
        val id = service.launch("nordwing", owner.id!!, draft(budget = "1000").id).id

        assertThat(service.attachEvent(id, "t1", BigDecimal("600"))).isTrue()
        assertThat(service.remainingBudget(brand.id!!, id)).isEqualByComparingTo("400.00")

        // 600 + 500 would promise more than the campaign has, and the promise
        // is the thing escrow has to cover.
        assertThat(service.attachEvent(id, "t2", BigDecimal("500"))).isFalse()
        assertThat(service.attachEvent(id, "t2", BigDecimal("400"))).isTrue()
        assertThat(service.remainingBudget(brand.id!!, id)).isEqualByComparingTo("0.00")
    }

    @Test
    fun `a draft takes no events at all`() {
        // Nothing is escrowed for a draft, so an event booked against one would
        // advertise a prize nobody is holding.
        assertThat(service.attachEvent(draft().id, "t1", BigDecimal("100"))).isFalse()
    }

    @Test
    fun `another brand's campaign is invisible rather than forbidden`() {
        val id = draft().id

        assertThat(service.remainingBudget(brand.id!! + 99, id)).isNull()
    }

    @Test
    fun `cancelling waits for the events that are still running`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.attachEvent(id, "t1", BigDecimal("500"))

        assertThatThrownBy {
            service.cancel("nordwing", owner.id!!, id)
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("still has events running")
    }

    @Test
    fun `cancelling a campaign that committed nothing charges nothing`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        val campaign = service.cancel("nordwing", owner.id!!, id)

        assertThat(campaign.status).isEqualTo("CANCELLED")

        // settlePot with no entries releases the whole hold and books no row —
        // a launch thought better of costs the brand nothing.
        val settled = callsTo("settlePot").single().arguments

        assertThat(settled[0]).isEqualTo(MoneyService.REF_SPONSORSHIP)
        assertThat(settled[1]).isEqualTo(id.toString())
        assertThat(settled[2] as Map<*, *>).isEmpty()
        assertThat(settled[4]).isEqualTo(BalanceTxType.SPONSORSHIP_FEE)
    }

    @Test
    fun `the fee is charged on what was committed, not on what was budgeted`() {
        // 20,000 promised, 1,000 committed: the fee due is 100, not 2,000.
        val id = service.launch("nordwing", owner.id!!, draft(budget = "20000").id).id

        service.attachEvent(id, "t1", BigDecimal("1000"))
        settle("t1")

        service.completeIfSettled(id)

        val charged = callsTo("settlePot").single().arguments[2] as Map<*, *>

        assertThat(charged).hasSize(1)
        assertThat(charged[owner.id!!] as BigDecimal).isEqualByComparingTo("100.00")

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.COMPLETED)
    }

    @Test
    fun `the stamps a campaign keeps are the clock's, not the wall's`() {
        // `fundedAt` and `endsAt` already come from the injected clock;
        // `settledAt` and an event's `escrowedAt` were `Date()`, so a test that
        // moves time could not read them and a replay could not reproduce them.
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.attachEvent(id, "t1", BigDecimal("500"))

        assertThat(campaignEvents.all().single().escrowedAt).isEqualTo(Date.from(clock.instant()))

        clock.advance(Duration.ofHours(3))
        settle("t1")
        service.completeIfSettled(id)

        assertThat(campaigns.all().single().settledAt).isEqualTo(Date.from(clock.instant()))
    }

    @Test
    fun `a campaign closes only once its last event has settled`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.attachEvent(id, "t1", BigDecimal("500"))
        service.attachEvent(id, "t2", BigDecimal("500"))
        settle("t1")

        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.LIVE)

        settle("t2")
        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.COMPLETED)
    }

    @Test
    fun `a live campaign with no events yet is left open`() {
        // Its first event has not been created; "every event has settled" is
        // vacuously true and must not be read as "it is over".
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.LIVE)
    }

    @Test
    fun `with brand money off the whole fee path stays inert`() {
        service = build(isMoneyOn = false)

        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.attachEvent(id, "t1", BigDecimal("500"))
        settle("t1")
        service.completeIfSettled(id)

        assertThat(callsTo("reserve")).isEmpty()
        assertThat(callsTo("settlePot")).isEmpty()
        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.COMPLETED)
    }

    @Test
    fun `every campaign move is signed`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.cancel("nordwing", owner.id!!, id)

        assertThat(audit.actions()).containsExactly(
            SponsorAuditEvent.CAMPAIGN_CREATED,
            SponsorAuditEvent.CAMPAIGN_LAUNCHED,
            SponsorAuditEvent.CAMPAIGN_CANCELLED,
        )
    }

    /**
     * Recorded invocations, read back rather than matched — the convention
     * `TournamentSponsorSettlementTest` sets, and for its reason: `settlePot`
     * takes seven parameters and a half-built matcher stack surfaces as an
     * unrelated failure in some later test.
     */
    private fun callsTo(name: String): List<Invocation> =
        mockingDetails(money).invocations.filter { it.method.name == name }

    @Test
    fun `the detail nests each event's tournament so a campaign reads as events`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.attachEvent(id, "t1", BigDecimal("500"))
        givenRows(row("t1", name = "Nordwing Weekly #12"))

        val event = service.get("nordwing", owner.id!!, id).events.single()

        assertThat(event.tournamentId).isEqualTo("t1")
        assertThat(event.tournament?.name).isEqualTo("Nordwing Weekly #12")
        assertThat(event.tournament?.status).isEqualTo("SCHEDULED")
        assertThat(event.boost).isEqualByComparingTo("500")
    }

    @Test
    fun `an event whose tournament is gone still shows its money`() {
        // The row can vanish; what the brand was charged did not.
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.attachEvent(id, "t1", BigDecimal("500"))

        val event = service.get("nordwing", owner.id!!, id).events.single()

        assertThat(event.tournament).isNull()
        assertThat(event.tournamentId).isEqualTo("t1")
        assertThat(event.boost).isEqualByComparingTo("500")
    }

    @Test
    fun `a launchable draft is blocked by nothing`() {
        assertThat(service.get("nordwing", owner.id!!, draft().id).launchBlockers).isEmpty()
    }

    @Test
    fun `a draft with no budget says so before the button is pressed`() {
        val campaign = service.get("nordwing", owner.id!!, draft(budget = "0").id)

        assertThat(campaign.launchBlockers).contains(SponsorCampaignBlocker.NO_BUDGET.name)
    }

    @Test
    fun `a billing member who cannot cover the fee is named as the blocker`() {
        given(money.hasMoneyOnBalance(owner, BigDecimal("2000.00"))).willReturn(false)

        val campaign = service.get("nordwing", owner.id!!, draft().id)

        assertThat(campaign.launchBlockers).contains(SponsorCampaignBlocker.FEE_NOT_COVERED.name)
    }

    @Test
    fun `the same predicate that reports a blocker is the one that refuses`() {
        // The whole point of the blocker list: a disabled button and a 409
        // cannot disagree about whether a launch is possible.
        val id = draft(budget = "0").id

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers)
            .contains(SponsorCampaignBlocker.NO_BUDGET.name)

        assertThatThrownBy { service.launch("nordwing", owner.id!!, id) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("needs a budget")
    }

    @Test
    fun `close is blocked by the events still running, and names them`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.attachEvent(id, "t1", BigDecimal("500"))
        service.attachEvent(id, "t2", BigDecimal("500"))
        settle("t1")

        val campaign = service.get("nordwing", owner.id!!, id)

        assertThat(campaign.closeBlockers).containsExactly(SponsorCampaignBlocker.EVENTS_STILL_RUNNING.name)
        assertThat(campaign.blockingTournamentIds).containsExactly("t2")

        assertThatThrownBy { service.cancel("nordwing", owner.id!!, id) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("still has events running")
    }

    /** A draft on [packageId], with prize boosts and missions apart, the way the dialog sends them. */
    private fun open(
        packageId: String?,
        budget: String = "2000",
        missions: String = "500",
    ) = service.create(
        "nordwing",
        owner.id!!,
        SponsorCampaignCreateDto(
            name = "Spring arenas",
            prizeBoostBudget = BigDecimal(budget),
            missionBudget = BigDecimal(missions),
            packageId = packageId,
        ),
    )

    /** A Series Partner campaign launched now, clear of its floor. */
    private fun launchedSeries(): Long = service.launch("nordwing", owner.id!!, open("series", budget = "3000").id).id

    @Test
    fun `a campaign records the self-serve package it was opened on`() {
        assertThat(open("series").packageId).isEqualTo("series")
        assertThat(open("event").packageId).isEqualTo("event")

        assertThat(campaigns.all().map { it.packageId }).containsExactly("series", "event")
    }

    @Test
    fun `a campaign opened without a package still opens, with none recorded`() {
        // A client from before packages sends none; its drafts must keep working.
        assertThat(open(packageId = null).packageId).isNull()
        assertThat(campaigns.all().single().packageId).isNull()
    }

    @Test
    fun `a package that is not sold self-serve is refused at create`() {
        // Title Partner is a conversation, not a purchase.
        assertThatThrownBy { open("title") }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST) }
            .hasMessageContaining("That package is not sold self-serve")

        assertThat(campaigns.all()).isEmpty()
    }

    @Test
    fun `an unknown package is refused the same way`() {
        assertThatThrownBy { open("platinum") }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST) }
            .hasMessageContaining("That package is not sold self-serve")

        assertThat(campaigns.all()).isEmpty()
    }

    @Test
    fun `editing a draft keeps the package it was opened on`() {
        // An edit replaces every field it carries, and it carries no package:
        // it must neither read nor clear the one the draft has.
        val id = open("series").id

        val edited =
            service.update(
                "nordwing",
                owner.id!!,
                id,
                SponsorCampaignUpdateDto(name = "Renamed", prizeBoostBudget = BigDecimal("4000"), missionBudget = BigDecimal("100")),
            )

        assertThat(edited.packageId).isEqualTo("series")
        assertThat(campaigns.all().single().packageId).isEqualTo("series")
    }

    @Test
    fun `prize boosts plus missions under the package minimum block the launch, and the launch refuses with 400`() {
        // Series Partner starts at 2,500: 2,000 of boosts and 400 of missions is 2,400.
        val id = open("series", budget = "2000", missions = "400").id

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers)
            .containsExactly(SponsorCampaignBlocker.BELOW_PACKAGE_MINIMUM.name)

        assertThatThrownBy { service.launch("nordwing", owner.id!!, id) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST) }

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.DRAFT)
        assertThat(callsTo("reserve")).isEmpty()
    }

    @Test
    fun `an Event Sponsor campaign has a floor of its own`() {
        val id = open("event", budget = "499.99", missions = "0").id

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers)
            .containsExactly(SponsorCampaignBlocker.BELOW_PACKAGE_MINIMUM.name)
    }

    @Test
    fun `a budget at the package minimum or above is not held back by it`() {
        // Boosts and missions count together: 2,000 + 500 is the floor exactly.
        val atFloor = open("series", budget = "2000", missions = "500").id
        val boostsAlone = open("series", budget = "3000", missions = "0").id
        val eventAtFloor = open("event", budget = "500", missions = "0").id

        listOf(atFloor, boostsAlone, eventAtFloor).forEach { id ->
            assertThat(service.get("nordwing", owner.id!!, id).launchBlockers).isEmpty()
        }

        assertThat(service.launch("nordwing", owner.id!!, atFloor).status).isEqualTo("LIVE")
    }

    @Test
    fun `a campaign without a package has no floor`() {
        val id = open(packageId = null, budget = "1", missions = "0").id

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers).isEmpty()
    }

    @Test
    fun `the package floor is named after the budget and before who pays`() {
        // The cheapest and most fundamental first: no budget at all, then the
        // package's floor, then the billing member.
        members.all().filter { it.isBilling }.forEach { members.save(it.copy(isBilling = false)) }

        val id = open("series", budget = "0", missions = "0").id

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers).containsExactly(
            SponsorCampaignBlocker.NO_BUDGET.name,
            SponsorCampaignBlocker.BELOW_PACKAGE_MINIMUM.name,
            SponsorCampaignBlocker.NO_BILLING_MEMBER.name,
        )
    }

    @Test
    fun `a youth event and a money mission in one draft block the launch, and the launch refuses with 409`() {
        // Each half is refused as it is added; this is the backstop for a
        // draft that holds both anyway (EG-602).
        val id = open(packageId = null, budget = "1000", missions = "100").id

        holdYouthEventAndMoneyMission(id)

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers)
            .containsExactly(SponsorCampaignBlocker.YOUTH_MONEY_MISSION.name)

        assertThatThrownBy { service.launch("nordwing", owner.id!!, id) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT) }

        assertThat(campaigns.findById(id).get().status).isEqualTo(SponsorCampaignStatus.DRAFT)
        assertThat(callsTo("reserve")).isEmpty()
    }

    @Test
    fun `the youth clash is named after the package floor and before who pays`() {
        members.all().filter { it.isBilling }.forEach { members.save(it.copy(isBilling = false)) }

        val id = open("series", budget = "1000", missions = "100").id

        holdYouthEventAndMoneyMission(id)

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers).containsExactly(
            SponsorCampaignBlocker.BELOW_PACKAGE_MINIMUM.name,
            SponsorCampaignBlocker.YOUTH_MONEY_MISSION.name,
            SponsorCampaignBlocker.NO_BILLING_MEMBER.name,
        )
    }

    @Test
    fun `a campaign without a term whose every event has already run is blocked, and the launch refuses with 409 and says why`() {
        // Launched, the hourly sweep would close it within the hour: a
        // campaign without a term closes once everything it holds has settled,
        // and its missions would end with it (EG-605).
        val id = open(packageId = null, budget = "1000", missions = "100").id

        attachAtNoBoost(id, "paid")
        attachAtNoBoost(id, "done")
        settle("paid")
        givenRows(row("done", status = TournamentStatus.COMPLETED, sponsorBoost = "0"))

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers).containsExactly("EVENTS_ALREADY_RUN")

        assertThatThrownBy { service.launch("nordwing", owner.id!!, id) }
            .isInstanceOfSatisfying(ApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT)
                assertThat(it.reason).isEqualTo("Every event in this campaign has already run; add an upcoming one or take them out.")
            }

        assertThat(campaigns.findById(id).get().status).isEqualTo(SponsorCampaignStatus.DRAFT)
        assertThat(callsTo("reserve")).isEmpty()
        verify(missionService, org.mockito.Mockito.never()).activate(id)
    }

    @Test
    fun `an Event Sponsor campaign has no term either, and is blocked the same way`() {
        val id = open("event", budget = "600").id

        attachAtNoBoost(id, "paid")
        settle("paid")

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers).containsExactly("EVENTS_ALREADY_RUN")
    }

    @Test
    fun `an upcoming event beside the ones that have run leaves the launch open`() {
        val id = open(packageId = null, budget = "1000", missions = "100").id

        attachAtNoBoost(id, "paid")
        attachAtNoBoost(id, "soon")
        settle("paid")
        givenRows(row("soon"))

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers).isEmpty()
        assertThat(service.launch("nordwing", owner.id!!, id).status).isEqualTo("LIVE")
    }

    @Test
    fun `a Series campaign may launch holding only events that have run, since its term keeps it open`() {
        val id = open("series", budget = "3000").id

        attachAtNoBoost(id, "paid")
        settle("paid")

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers).isEmpty()
        assertThat(service.launch("nordwing", owner.id!!, id).status).isEqualTo("LIVE")
    }

    @Test
    fun `the events that have run are named after the youth clash and before who pays`() {
        members.all().filter { it.isBilling }.forEach { members.save(it.copy(isBilling = false)) }

        val id = open(packageId = null, budget = "1000", missions = "100").id

        holdYouthEventAndMoneyMission(id)
        settle("youth01")

        assertThat(service.get("nordwing", owner.id!!, id).launchBlockers).containsExactly(
            SponsorCampaignBlocker.YOUTH_MONEY_MISSION.name,
            "EVENTS_ALREADY_RUN",
            SponsorCampaignBlocker.NO_BILLING_MEMBER.name,
        )
    }

    /** Puts a youth event and a CASH mission into the draft [id], however they got there. */
    private fun holdYouthEventAndMoneyMission(id: Long) {
        val campaign = campaigns.findById(id).get()

        campaignEvents.save(SponsorCampaignEvent(campaign = campaign, tournamentId = "youth01"))
        missions.save(
            SponsorMission(
                campaign = campaign,
                template = MissionTemplate.SOLVE_PUZZLE,
                rewardAmount = BigDecimal("2"),
                totalBudget = BigDecimal("100"),
            ),
        )
        given(tournaments.anyYouth(nn(anyCollection()))).willReturn(true)
    }

    @Test
    fun `a Series Partner campaign's term runs thirty days from its launch`() {
        val launchedAt = clock.now

        val campaign = service.launch("nordwing", owner.id!!, open("series", budget = "3000").id)

        assertThat(campaign.fundedAt).isEqualTo(launchedAt.toEpochMilli())
        assertThat(campaign.endsAt).isEqualTo(launchedAt.plus(Duration.ofDays(30)).toEpochMilli())
        assertThat(campaign.takesEvents).isTrue()
        assertThat(campaigns.all().single().endsAt).isEqualTo(Date.from(launchedAt.plus(Duration.ofDays(30))))
    }

    @Test
    fun `an Event Sponsor campaign and one without a package have no term`() {
        val event = service.launch("nordwing", owner.id!!, open("event", budget = "600").id)
        val none = service.launch("nordwing", owner.id!!, open(packageId = null).id)

        assertThat(event.endsAt).isNull()
        assertThat(none.endsAt).isNull()
        assertThat(event.takesEvents).isTrue()
        assertThat(none.takesEvents).isTrue()
        assertThat(campaigns.all().map { it.endsAt }).containsOnlyNulls()
    }

    @Test
    fun `a draft takes no events, and says so`() {
        assertThat(open("series", budget = "3000").takesEvents).isFalse()
    }

    @Test
    fun `a campaign takes events up to the end of its term and none after it`() {
        val id = launchedSeries()

        clock.advance(Duration.ofDays(30).minusSeconds(1))

        assertThat(service.attachEvent(id, "t1", BigDecimal("100"))).isTrue()
        assertThat(service.remainingBudget(brand.id!!, id)).isEqualByComparingTo("2900.00")
        assertThat(service.get("nordwing", owner.id!!, id).takesEvents).isTrue()

        clock.advance(Duration.ofSeconds(1))

        assertThat(service.attachEvent(id, "t2", BigDecimal("100"))).isFalse()
        // Null is what the tournament create path reads as "this campaign is
        // not live" (SPONSOR_CAMPAIGN_NOT_LIVE).
        assertThat(service.remainingBudget(brand.id!!, id)).isNull()
        assertThat(service.get("nordwing", owner.id!!, id).takesEvents).isFalse()
        assertThat(campaignEvents.all().map { it.tournamentId }).containsExactly("t1")
    }

    @Test
    fun `a campaign with a term stays open until the term ends, however its events went`() {
        // Every event settled on day three is not the end: the brand bought
        // thirty days, and a later event may still join.
        val id = launchedSeries()

        service.attachEvent(id, "t1", BigDecimal("500"))
        settle("t1")
        clock.advance(Duration.ofDays(3))

        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.LIVE)
        assertThat(callsTo("settlePot")).isEmpty()
    }

    @Test
    fun `a campaign past its term with no events completes and gives its hold back`() {
        // Left open, a Series campaign nobody used would hold its fee and its
        // mission money for ever.
        val id = launchedSeries()

        clock.advance(Duration.ofDays(30))

        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.COMPLETED)
        // Nothing committed, nothing charged: the whole hold comes back.
        assertThat(callsTo("settlePot").single().arguments[2] as Map<*, *>).isEmpty()
        assertThat(audit.actions()).contains(SponsorAuditEvent.CAMPAIGN_COMPLETED)
    }

    @Test
    fun `a campaign past its term waits for the events still running, then completes`() {
        val id = launchedSeries()

        service.attachEvent(id, "t1", BigDecimal("500"))
        clock.advance(Duration.ofDays(31))

        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.LIVE)

        settle("t1")
        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.COMPLETED)
    }

    @Test
    fun `a campaign without a term keeps closing on its last receipt, however long it runs`() {
        val id = service.launch("nordwing", owner.id!!, open("event", budget = "600").id).id

        clock.advance(Duration.ofDays(400))
        service.completeIfSettled(id)

        // Still open for its first event, a year on.
        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.LIVE)
        assertThat(service.attachEvent(id, "t1", BigDecimal("100"))).isTrue()

        settle("t1")
        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.COMPLETED)
    }

    @Test
    fun `the live campaigns past their term are the ones the sweep is handed, and only those`() {
        // Thirty days on: the first Series campaign's term is over (to the
        // second), a campaign with no term never ends, a draft never started
        // one, and the Series campaign launched ten days later has ten left.
        val ended = launchedSeries()

        service.launch("nordwing", owner.id!!, open("event", budget = "600").id)
        open("series", budget = "3000")
        clock.advance(Duration.ofDays(10))
        launchedSeries()
        clock.advance(Duration.ofDays(20))

        assertThat(campaigns.all()).hasSize(4)
        assertThat(service.liveIdsToSweep()).containsExactly(ended)
    }

    @Test
    fun `the package and the term reach the wire as an id, epoch millis and a flag`() {
        val campaign = service.launch("nordwing", owner.id!!, open("series", budget = "3000").id)

        val json = ObjectMapper().writeValueAsString(campaign)

        assertThat(json).contains("\"packageId\":\"series\"")
        assertThat(json).contains("\"endsAt\":${clock.now.plus(Duration.ofDays(30)).toEpochMilli()}")
        assertThat(json).contains("\"takesEvents\":true")
    }

    @Test
    fun `an attached event that ended with no sponsor money counts as settled, since no receipt will ever come for it`() {
        // A zero-amount event gets no receipt (the tournament publishes none
        // below a positive amount), and with brand money off every brand event
        // is one. Read off the receipts alone, a campaign holding one never
        // closed, and could not be cancelled either (EG-605).
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        attachAtNoBoost(id, "done")
        attachAtNoBoost(id, "off")
        givenRows(
            row("done", status = TournamentStatus.COMPLETED, sponsorBoost = "0"),
            row("off", status = TournamentStatus.CANCELED, sponsorBoost = "0.00"),
        )

        val campaign = service.get("nordwing", owner.id!!, id)

        assertThat(campaign.events.map { it.settled }).containsExactly(true, true)
        assertThat(campaign.closeBlockers).isEmpty()
        assertThat(campaign.blockingTournamentIds).isEmpty()

        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.COMPLETED)
    }

    @Test
    fun `an event still to run, or one that ended with sponsor money and no receipt yet, is not settled`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        attachAtNoBoost(id, "soon")
        attachAtNoBoost(id, "live")
        attachAtNoBoost(id, "paid")
        givenRows(
            row("soon", sponsorBoost = "0"),
            row("live", status = TournamentStatus.RUNNING, sponsorBoost = "0"),
            row("paid", status = TournamentStatus.COMPLETED, sponsorBoost = "500"),
        )

        val campaign = service.get("nordwing", owner.id!!, id)

        assertThat(campaign.events.associate { it.tournamentId to it.settled })
            .isEqualTo(mapOf("soon" to false, "live" to false, "paid" to false))
        // "soon" was added at no boost and has not started: a cancel would
        // take it out rather than wait for it, so it holds nothing up.
        assertThat(campaign.blockingTournamentIds).containsExactly("live", "paid")

        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.LIVE)
    }

    @Test
    fun `the tournaments are asked once, about the events without a receipt, and not at all when every one has one`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        attachAtNoBoost(id, "t1")
        attachAtNoBoost(id, "t2")
        settle("t1")

        service.completeIfSettled(id)

        assertThat(rowsAskedFor()).containsExactly(listOf("t2"))

        settle("t2")
        clearInvocations(tournaments)
        service.completeIfSettled(id)

        assertThat(rowsAskedFor()).isEmpty()
        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.COMPLETED)
    }

    @Test
    fun `the detail asks the tournaments once for both its rows and what has settled`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        attachAtNoBoost(id, "t1")
        attachAtNoBoost(id, "t2")
        givenRows(row("t1"), row("t2", status = TournamentStatus.CANCELED, sponsorBoost = "0"))

        val campaign = service.get("nordwing", owner.id!!, id)

        assertThat(rowsAskedFor()).hasSize(1)
        assertThat(campaign.events.associate { it.tournamentId to it.settled }).isEqualTo(mapOf("t1" to false, "t2" to true))
        assertThat(campaign.events.map { it.tournament?.id }).containsExactly("t1", "t2")
    }

    @Test
    fun `a live campaign without a term is handed to the sweep once it holds events, and not before`() {
        // Its events may all end with no sponsor money, and then no receipt
        // ever comes to close it (EG-605). A draft is never handed over.
        val empty = service.launch("nordwing", owner.id!!, open("event", budget = "600").id).id
        val holding = service.launch("nordwing", owner.id!!, open("event", budget = "600").id).id
        val draft = open(packageId = null).id

        attachAtNoBoost(holding, "t1")
        attachAtNoBoost(draft, "t2")

        assertThat(service.liveIdsToSweep()).containsExactly(holding)
        assertThat(empty).isNotEqualTo(holding)
    }

    @Test
    fun `cancelling takes out the events attached at no boost that have not started, and ends the missions with the rest`() {
        // Their prize money is their own and stays where it is; they go back
        // on the list for another campaign (EG-605 ruling).
        val id = open(packageId = null, budget = "1000", missions = "100").id

        attachAtNoBoost(id, "soon")
        attachAtNoBoost(id, "later")
        givenRows(row("soon", sponsorBoost = "0"), row("later", sponsorBoost = "250"))

        val before = service.get("nordwing", owner.id!!, id)

        assertThat(before.closeBlockers).isEmpty()
        assertThat(before.blockingTournamentIds).isEmpty()

        val cancelled = service.cancel("nordwing", owner.id!!, id)

        assertThat(cancelled.status).isEqualTo("CANCELLED")
        assertThat(cancelled.events).isEmpty()
        assertThat(campaignEvents.all()).isEmpty()
        assertThat(audit.actions().filter { it == SponsorAuditEvent.CAMPAIGN_EVENT_REMOVED }).hasSize(2)
        assertThat(audit.actions().last()).isEqualTo(SponsorAuditEvent.CAMPAIGN_CANCELLED)
        verify(missionService).close(id)
    }

    @Test
    fun `an event the campaign boosted still holds the cancel up while it runs, and nothing is taken out`() {
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        service.attachEvent(id, "boosted", BigDecimal("500"))
        attachAtNoBoost(id, "soon")
        givenRows(row("boosted"), row("soon", sponsorBoost = "0"))

        val campaign = service.get("nordwing", owner.id!!, id)

        assertThat(campaign.closeBlockers).containsExactly(SponsorCampaignBlocker.EVENTS_STILL_RUNNING.name)
        assertThat(campaign.blockingTournamentIds).containsExactly("boosted")

        assertThatThrownBy { service.cancel("nordwing", owner.id!!, id) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("still has events running")

        assertThat(campaignEvents.all().map { it.tournamentId }).containsExactly("boosted", "soon")
        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.LIVE)
    }

    @Test
    fun `an event attached at no boost that has started holds the cancel up until it ends`() {
        val id = open(packageId = null).id

        attachAtNoBoost(id, "live")
        givenRows(row("live", status = TournamentStatus.RUNNING, sponsorBoost = "0"))

        assertThat(service.get("nordwing", owner.id!!, id).blockingTournamentIds).containsExactly("live")
        assertThatThrownBy { service.cancel("nordwing", owner.id!!, id) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("still has events running")
        assertThat(campaignEvents.all()).hasSize(1)
    }

    @Test
    fun `cancelling and closing take the brand's row lock`() {
        // The lock every writer of a campaign takes (EG-605); what it keeps
        // apart is proved against Postgres in SponsorCampaignEventsTest.
        val live = service.launch("nordwing", owner.id!!, draft().id).id

        sponsors.locked.clear()
        service.completeIfSettled(live)

        assertThat(sponsors.locked).containsExactly(brand.id)

        sponsors.locked.clear()
        service.cancel("nordwing", owner.id!!, live)

        assertThat(sponsors.locked).containsExactly(brand.id)
    }

    @Test
    fun `editing and launching take the brand's row lock too`() {
        // An edit or a launch that read the draft before a cancel, or each
        // other, committed wrote back the status and the funder it had read
        // (EG-606); what the lock keeps apart is proved against Postgres in
        // SponsorCampaignLaunchRaceTest.
        val id = draft().id

        sponsors.locked.clear()
        service.update("nordwing", owner.id!!, id, SponsorCampaignUpdateDto(name = "Summer arenas", prizeBoostBudget = BigDecimal("1000")))

        assertThat(sponsors.locked).containsExactly(brand.id)

        sponsors.locked.clear()
        service.launch("nordwing", owner.id!!, id)

        assertThat(sponsors.locked).containsExactly(brand.id)
    }

    @Test
    fun `a campaign with more receipt-less events than one read of the tournaments answers still settles every one`() {
        // rowsByIds answers at most 200 ids; the rest used to go unasked and
        // count as running, so such a campaign never closed.
        val id = service.launch("nordwing", owner.id!!, draft().id).id

        (1..450).forEach { attachAtNoBoost(id, "t$it") }
        given(tournaments.rowsByIds(nn(anyCollection()))).willAnswer { asked ->
            (asked.arguments[0] as Collection<*>).take(200).map {
                row(it as String, status = TournamentStatus.COMPLETED, sponsorBoost = "0")
            }
        }

        service.completeIfSettled(id)

        assertThat(campaigns.all().single().status).isEqualTo(SponsorCampaignStatus.COMPLETED)
        assertThat(rowsAskedFor()).hasSize(3).allSatisfy({ assertThat(it).hasSizeLessThanOrEqualTo(200) })
    }

    /** [tournamentId] in [campaignId] at no boost, as the campaign builder attaches it (EG-605). */
    private fun attachAtNoBoost(
        campaignId: Long,
        tournamentId: String,
    ) {
        campaignEvents.save(SponsorCampaignEvent(campaign = campaigns.findById(campaignId).get(), tournamentId = tournamentId))
    }

    /** The id lists `rowsByIds` was asked about, in order. */
    private fun rowsAskedFor(): List<List<Any?>> =
        mockingDetails(tournaments)
            .invocations
            .filter { it.method.name == "rowsByIds" }
            .map { (it.arguments[0] as Collection<*>).toList() }

    /** Rows the tournament module would answer with for this campaign. */
    private fun givenRows(vararg rows: SponsorTournamentRow) {
        given(tournaments.rowsByIds(nn(anyCollection()))).willReturn(rows.toList())
    }

    /** Mockito's `any()` hands back null, which a non-null Kotlin parameter rejects. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun row(
        id: String,
        name: String = "Friday Night Blitz",
        status: TournamentStatus = TournamentStatus.SCHEDULED,
        sponsorBoost: String = "500",
    ) = SponsorTournamentRow(
        id = id,
        name = name,
        slug = "fnb9xk2",
        speed = Speed.BLITZ,
        timeBaseMs = 180_000,
        timeIncrementMs = 0,
        startsAt = Instant.parse("2026-08-24T18:00:00Z"),
        endsAt = Instant.parse("2026-08-24T19:00:00Z"),
        status = status,
        youth = false,
        eventClass = EventClass.RATED,
        entrants = 12,
        pool = BigDecimal("1500"),
        sponsorBoost = BigDecimal(sponsorBoost),
        winnerNickname = null,
        winnerAvatarUrl = null,
    )

    /** The receipt is what "settled" means — see `SponsorCampaignService`. */
    private fun settle(tournamentId: String) {
        settlements.save(
            SponsorSettlement(
                sponsorId = brand.id!!,
                tournamentId = tournamentId,
                funderUserId = owner.id!!,
                boostPromised = BigDecimal.ZERO,
                boostPaid = BigDecimal.ZERO,
                boostRefunded = BigDecimal.ZERO,
                paidAt = Date(),
            ),
        )
    }
}
