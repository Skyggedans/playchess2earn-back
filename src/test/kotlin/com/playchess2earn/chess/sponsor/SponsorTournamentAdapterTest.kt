package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignCreateDto
import com.playchess2earn.chess.tournament.SponsorFundingRefusal
import com.playchess2earn.chess.tournament.SponsorFundingResult
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The one question `tournament` asks about a brand, and the answers a refusal
 * can carry.
 *
 * Five things can go wrong on the way to a funding and they collapse to three
 * reasons on purpose: anything about the brand's own state, or the caller's
 * standing with it, is `NOT_ALLOWED` — telling a stranger that a brand exists
 * but is unverified, or that they are a member but the wrong kind, is an
 * oracle. Nobody to bill and a campaign that is not running are different
 * screens with different remedies, so those two keep their own reason. A
 * youth event adds two more (EG-602), told only after all of those.
 */
class SponsorTournamentAdapterTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var campaigns: SponsorCampaignService
    private lateinit var campaignRows: FakeSponsorCampaignRepository
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var gates: SponsorGates

    private val owner = testUser(1, "m.lindqvist")
    private val finance = testUser(2, "k.moller")
    private val analyst = testUser(3, "j.berg")

    private lateinit var brand: Sponsor

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        campaigns = mock(SponsorCampaignService::class.java)
        campaignRows = FakeSponsorCampaignRepository()
        missions = FakeSponsorMissionRepository()
        gates = SponsorGates(missions, FakeSponsorCampaignEventRepository(), mock(TournamentQueryService::class.java))

        brand = sponsors.save(
            Sponsor(slug = "nordwing", name = "NORDWING", accent = "#c9d645", status = SponsorStatus.VERIFIED),
        )
        members.save(SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER))
        members.save(SponsorMember(sponsor = brand, user = finance, role = SponsorRole.FINANCE, isBilling = true))
        members.save(SponsorMember(sponsor = brand, user = analyst, role = SponsorRole.ANALYST))
    }

    private fun adapter(
        sponsorEnforce: Boolean = true,
        moneyEnforce: Boolean = true,
    ) = SponsorTournamentAdapter(
        sponsors,
        members,
        SponsorProperties(
            enforce = sponsorEnforce,
            minEventBoost = BigDecimal("50"),
            maxEventBoost = BigDecimal("900"),
        ),
        MoneyProperties(enforce = moneyEnforce),
        campaigns,
        gates,
    )

    @Test
    fun aSpenderOfAVerifiedBrandGetsTheKitAndTheBillingMember() {
        val result = adapter().resolveFunding(brand.id!!, campaignId = null, actorUserId = owner.id!!, youth = false)

        assertThat(result).isInstanceOf(SponsorFundingResult.Funded::class.java)

        val funding = (result as SponsorFundingResult.Funded).funding

        assertThat(funding.sponsorId).isEqualTo(brand.id)
        assertThat(funding.slug).isEqualTo("nordwing")
        assertThat(funding.name).isEqualTo("NORDWING")
        assertThat(funding.accent).isEqualTo("#c9d645")
        // The finance member is billed, not the owner who is creating the event.
        assertThat(funding.funder.id).isEqualTo(finance.id)
        assertThat(funding.minBoostUsd).isEqualByComparingTo("50")
        assertThat(funding.maxBoostUsd).isEqualByComparingTo("900")
        assertThat(funding.campaignId).isNull()
        assertThat(funding.remainingCampaignBudget).isNull()
        assertThat(funding.moneyAllowed).isTrue()
    }

    @Test
    fun moneyIsAllowedOnlyWhenBothSwitchesAreOn() {
        fun moneyAllowed(sponsorEnforce: Boolean, moneyEnforce: Boolean): Boolean {
            val result = adapter(sponsorEnforce, moneyEnforce).resolveFunding(brand.id!!, null, owner.id!!, youth = false)

            return (result as SponsorFundingResult.Funded).funding.moneyAllowed
        }

        assertThat(moneyAllowed(sponsorEnforce = true, moneyEnforce = false)).isFalse()
        assertThat(moneyAllowed(sponsorEnforce = false, moneyEnforce = true)).isFalse()
        assertThat(moneyAllowed(sponsorEnforce = true, moneyEnforce = true)).isTrue()
    }

    @Test
    fun anUnknownBrandIsNotAllowed() {
        assertThat(adapter().resolveFunding(sponsorId = 999L, campaignId = null, actorUserId = owner.id!!, youth = false))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun aBrandThatCannotSpendIsNotAllowedRatherThanDescribed() {
        // A draft brand and a missing brand answer the same way: the reason
        // must not tell a caller which of the two they hit.
        val draft = sponsors.save(Sponsor(slug = "draftco", name = "DRAFTCO", status = SponsorStatus.DRAFT))
        members.save(SponsorMember(sponsor = draft, user = owner, role = SponsorRole.OWNER, isBilling = true))

        assertThat(adapter().resolveFunding(draft.id!!, null, owner.id!!, youth = false))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun aStrangerIsNotAllowed() {
        assertThat(adapter().resolveFunding(brand.id!!, null, actorUserId = 404L, youth = false))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun aMemberWhoCannotSpendIsNotAllowed() {
        assertThat(adapter().resolveFunding(brand.id!!, null, analyst.id!!, youth = false))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun aBrandWithNobodyToBillIsRefusedForThat() {
        val unbilled = sponsors.save(Sponsor(slug = "acme", name = "ACME", status = SponsorStatus.VERIFIED))
        members.save(SponsorMember(sponsor = unbilled, user = owner, role = SponsorRole.OWNER))

        assertThat(adapter().resolveFunding(unbilled.id!!, null, owner.id!!, youth = false))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NO_BILLING_MEMBER))
    }

    @Test
    fun aCampaignTheServiceDoesNotVouchForIsRefusedAsNotLive() {
        // `remainingBudget` answers null for a campaign that is another brand's
        // as well as for one that is not running; both are "no campaign to
        // fund from", and the request is refused rather than funded outside it.
        given(campaigns.remainingBudget(brand.id!!, 7L)).willReturn(null)

        assertThat(adapter().resolveFunding(brand.id!!, campaignId = 7L, actorUserId = owner.id!!, youth = false))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.CAMPAIGN_NOT_LIVE))
    }

    @Test
    fun aLiveCampaignRidesOnTheFundingWithWhatItHasLeft() {
        given(campaigns.remainingBudget(brand.id!!, 7L)).willReturn(BigDecimal("1200"))

        val result = adapter().resolveFunding(brand.id!!, campaignId = 7L, actorUserId = owner.id!!, youth = false)
        val funding = (result as SponsorFundingResult.Funded).funding

        assertThat(funding.campaignId).isEqualTo(7L)
        assertThat(funding.remainingCampaignBudget).isEqualByComparingTo("1200")
    }

    @Test
    fun anEventBookedAgainstACampaignLocksTheBrandsRowBeforeAnythingIsHeld() {
        // The create path holds the funder's balance and then commits the
        // boost to the campaign. The sweep and a receipt close a campaign
        // under the brand's row lock, and charge its fee on what it committed:
        // locked here first, an event booked as the term ends waits for them,
        // or they for it, in one order and never on each other (EG-605).
        given(campaigns.remainingBudget(brand.id!!, 7L)).willReturn(BigDecimal("1200"))

        adapter().resolveFunding(brand.id!!, campaignId = 7L, actorUserId = owner.id!!, youth = false)

        assertThat(sponsors.locked).containsExactly(brand.id)

        sponsors.locked.clear()
        adapter().resolveFunding(brand.id!!, campaignId = null, actorUserId = owner.id!!, youth = false)

        assertThat(sponsors.locked).isEmpty()
    }

    @Test
    fun aCampaignPastItsTermIsRefusedAsNotLive() {
        // Through the real campaign service: the tournament create path asks
        // `remainingBudget`, and on the thirty-first day of a Series campaign
        // the answer must be "not live", not a day the brand never bought.
        val clock = MutableClock(Instant.parse("2026-10-16T12:00:00Z"))
        val service = campaignService(clock)
        val draft =
            service.create(
                "nordwing",
                owner.id!!,
                SponsorCampaignCreateDto(name = "Autumn series", prizeBoostBudget = BigDecimal("3000"), packageId = "series"),
            )
        val id = service.launch("nordwing", owner.id!!, draft.id).id
        val adapter =
            SponsorTournamentAdapter(sponsors, members, SponsorProperties(enforce = true), MoneyProperties(enforce = true), service, gates)

        clock.advance(Duration.ofDays(30).minusSeconds(1))

        assertThat(adapter.resolveFunding(brand.id!!, campaignId = id, actorUserId = owner.id!!, youth = false))
            .isInstanceOf(SponsorFundingResult.Funded::class.java)

        clock.advance(Duration.ofSeconds(1))

        assertThat(adapter.resolveFunding(brand.id!!, campaignId = id, actorUserId = owner.id!!, youth = false))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.CAMPAIGN_NOT_LIVE))
        assertThat(adapter.attachToCampaign(id, "t1", BigDecimal("100"))).isFalse()
    }

    @Test
    fun aYouthEventForABrandNotCarriedForAllAgesIsRefusedForThat() {
        // Verified by hand, so it may spend — and still not on juniors (EG-602).
        val betting = restrictedBrand()

        assertThat(adapter().resolveFunding(betting.id!!, null, owner.id!!, youth = false))
            .isInstanceOf(SponsorFundingResult.Funded::class.java)
        assertThat(adapter().resolveFunding(betting.id!!, null, owner.id!!, youth = true))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.YOUTH_CATEGORY))
    }

    @Test
    fun aStrangerAskingForAYouthEventStillHearsOnlyNotAllowed() {
        // The youth refusals come after every NOT_ALLOWED check, so they say
        // nothing about a brand to somebody who cannot spend for it.
        val betting = restrictedBrand()

        assertThat(adapter().resolveFunding(betting.id!!, null, actorUserId = 404L, youth = true))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
        assertThat(adapter().resolveFunding(betting.id!!, null, analyst.id!!, youth = true))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun aBrandWithNobodyToBillIsToldThatBeforeItsCategory() {
        val betting = restrictedBrand(billed = false)

        assertThat(adapter().resolveFunding(betting.id!!, null, owner.id!!, youth = true))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NO_BILLING_MEMBER))
    }

    @Test
    fun aYouthEventOfABrandCarriedForAllAgesIsFunded() {
        assertThat(adapter().resolveFunding(brand.id!!, null, owner.id!!, youth = true))
            .isInstanceOf(SponsorFundingResult.Funded::class.java)
    }

    @Test
    fun aYouthEventBookedAgainstACampaignThatPaysMoneyMissionsIsRefusedForThat() {
        val campaign = campaignWithCashMission()

        given(campaigns.remainingBudget(brand.id!!, campaign.id!!)).willReturn(BigDecimal("1200"))

        assertThat(adapter().resolveFunding(brand.id!!, campaign.id, owner.id!!, youth = false))
            .isInstanceOf(SponsorFundingResult.Funded::class.java)
        assertThat(adapter().resolveFunding(brand.id!!, campaign.id, owner.id!!, youth = true))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.YOUTH_MONEY_MISSION))
    }

    @Test
    fun aCampaignThatIsNotRunningIsToldBeforeItsMissionsAreRead() {
        // A campaign the service does not vouch for may be another brand's:
        // its missions are nobody else's business.
        val campaign = campaignWithCashMission()

        given(campaigns.remainingBudget(brand.id!!, campaign.id!!)).willReturn(null)

        assertThat(adapter().resolveFunding(brand.id!!, campaign.id, owner.id!!, youth = true))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.CAMPAIGN_NOT_LIVE))
    }

    /** A verified brand whose category a human had to clear, with the owner as its spender. */
    private fun restrictedBrand(billed: Boolean = true): Sponsor {
        val betting =
            sponsors.save(
                Sponsor(slug = "betco", name = "BETCO", category = SponsorCategory.BETTING, status = SponsorStatus.VERIFIED),
            )

        members.save(SponsorMember(sponsor = betting, user = owner, role = SponsorRole.OWNER, isBilling = billed))
        members.save(SponsorMember(sponsor = betting, user = analyst, role = SponsorRole.ANALYST))

        return betting
    }

    private fun campaignWithCashMission(): SponsorCampaign {
        val campaign = campaignRows.save(SponsorCampaign(sponsor = brand, name = "Juniors", missionBudget = BigDecimal("100")))

        missions.save(
            SponsorMission(
                campaign = campaign,
                template = MissionTemplate.SOLVE_PUZZLE,
                rewardAmount = BigDecimal("2"),
                totalBudget = BigDecimal("100"),
            ),
        )

        return campaign
    }

    /** The campaign service itself over in-memory rows, its time on [clock]. */
    private fun campaignService(clock: MutableClock) =
        SponsorCampaignService(
            sponsorRepository = sponsors,
            campaignRepository = FakeSponsorCampaignRepository(),
            campaignEventRepository = FakeSponsorCampaignEventRepository(),
            missionRepository = FakeSponsorMissionRepository(),
            missionService = mock(MissionService::class.java),
            quizService = mock(SponsorQuizService::class.java),
            memberRepository = members,
            settlementRepository = FakeSponsorSettlementRepository(),
            auditRepository = FakeSponsorAuditEventRepository(),
            // Every boolean true, so the fee is covered; see SponsorCampaignServiceTest.
            moneyService = mock(MoneyService::class.java) { if (it.method.returnType == Boolean::class.javaPrimitiveType) true else null },
            guard = SponsorGuard(sponsors, members),
            gates = gates,
            mapper = SponsorMapper(),
            tournamentQueryService = mock(TournamentQueryService::class.java),
            properties = SponsorProperties(enforce = true),
            moneyProperties = MoneyProperties(enforce = true),
            clock = clock,
        )
}
