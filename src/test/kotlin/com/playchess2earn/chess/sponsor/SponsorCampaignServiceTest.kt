package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignUpdateDto
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.invocation.Invocation
import java.math.BigDecimal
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
    private lateinit var settlements: FakeSponsorSettlementRepository
    private lateinit var audit: FakeSponsorAuditEventRepository
    private lateinit var money: MoneyService
    private lateinit var service: SponsorCampaignService

    private val owner = testUser(1, "m.lindqvist")
    private val analyst = testUser(2, "j.berg")

    private lateinit var brand: Sponsor

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        campaigns = FakeSponsorCampaignRepository()
        campaignEvents = FakeSponsorCampaignEventRepository()
        settlements = FakeSponsorSettlementRepository()
        audit = FakeSponsorAuditEventRepository()
        // Answers every boolean true so `hasMoneyOnBalance` does not refuse by
        // default, and records everything for the assertions below. Stubbing it
        // with matchers instead would leave a half-built matcher stack behind
        // on any test that throws — the reason `TournamentSponsorSettlementTest`
        // reads invocations back rather than matching them.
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
        campaignRepository = campaigns,
        campaignEventRepository = campaignEvents,
        memberRepository = members,
        settlementRepository = settlements,
        auditRepository = audit,
        moneyService = money,
        guard = SponsorGuard(sponsors, members),
        properties = SponsorProperties(enforce = isMoneyOn, platformFeeBps = 1000),
        moneyProperties = MoneyProperties(enforce = isMoneyOn),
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
