package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.tournament.EventClass
import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.tournament.TournamentStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Instant

/**
 * Gate 2, the event class (EG-602): a youth event takes only a brand carried
 * for all ages, and never shares a campaign with a money mission.
 *
 * The rule is pinned here once; the paths that ask it — the tournament create
 * path, the mission create path, the launch — prove only that they ask.
 */
class SponsorGatesTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var campaignEvents: FakeSponsorCampaignEventRepository
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var gates: SponsorGates

    /** The tournaments `tournament` would answer are for juniors. */
    private val youthEvents = mutableSetOf<String>()

    private lateinit var brand: Sponsor
    private lateinit var campaign: SponsorCampaign

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        campaigns = FakeSponsorCampaignRepository()
        campaignEvents = FakeSponsorCampaignEventRepository()
        missions = FakeSponsorMissionRepository()

        val tournaments =
            mock(TournamentQueryService::class.java) { invocation ->
                if (invocation.method.name == "anyYouth") {
                    (invocation.arguments[0] as Collection<*>).any { it in youthEvents }
                } else {
                    RETURNS_DEFAULTS.answer(invocation)
                }
            }

        gates = SponsorGates(missions, campaignEvents, tournaments)
        brand = brand(SponsorCategory.AVIATION_TRAVEL)
        campaign = campaignOf(brand)
    }

    @ParameterizedTest
    @EnumSource(SponsorCategory::class)
    fun `only a category carried for all ages may sponsor a youth event`(category: SponsorCategory) {
        val expected = if (category.policy == SponsorCategoryPolicy.ALLOWED) null else SponsorGateRefusal.YOUTH_CATEGORY

        assertThat(gates.youthRefusal(brand(category), campaignId = null)).isEqualTo(expected)
    }

    @Test
    fun `a restricted brand a human verified may spend, and still may not sponsor a youth event`() {
        // `canSpend` lets it through — verifying by hand is a call about
        // adults — so youth needs a check of its own on the category.
        val betting = brand(SponsorCategory.BETTING)

        assertThat(betting.canSpend).isTrue()
        assertThat(gates.youthRefusal(betting, campaignId = null)).isEqualTo(SponsorGateRefusal.YOUTH_CATEGORY)
    }

    @Test
    fun `a youth event cannot be booked against a campaign that pays a money mission`() {
        mission(campaign, MissionTemplate.SOLVE_PUZZLE)

        assertThat(gates.youthRefusal(brand, campaign.id)).isEqualTo(SponsorGateRefusal.YOUTH_MONEY_MISSION)
    }

    @Test
    fun `a code mission is never a money mission`() {
        mission(campaign, MissionTemplate.BRAND_QUIZ)

        assertThat(gates.youthRefusal(brand, campaign.id)).isNull()
        assertThat(gates.youthMoneyClash(campaign.id!!)).isFalse()
    }

    @Test
    fun `a campaign with no money mission takes a youth event`() {
        assertThat(gates.youthRefusal(brand, campaign.id)).isNull()
    }

    @Test
    fun `the category is told before the money missions`() {
        val betting = brand(SponsorCategory.BETTING)
        val itsCampaign = campaignOf(betting)

        mission(itsCampaign, MissionTemplate.SOLVE_PUZZLE)

        assertThat(gates.youthRefusal(betting, itsCampaign.id)).isEqualTo(SponsorGateRefusal.YOUTH_CATEGORY)
    }

    @Test
    fun `a campaign holding a youth event sells no money mission`() {
        attach(campaign, "casual01")
        attach(campaign, "youth01", youth = true)

        assertThat(gates.holdsYouthEvent(campaign.id!!)).isTrue()
        assertThat(gates.cashMissionRefusal(campaign.id!!)).isEqualTo(SponsorGateRefusal.YOUTH_MONEY_MISSION)
    }

    @Test
    fun `a campaign whose events are none of them for juniors sells money missions`() {
        attach(campaign, "casual01")

        assertThat(gates.holdsYouthEvent(campaign.id!!)).isFalse()
        assertThat(gates.cashMissionRefusal(campaign.id!!)).isNull()
        assertThat(gates.cashMissionRefusal(campaignOf(brand).id!!)).isNull()
    }

    @Test
    fun `another campaign's youth event does not count against this one`() {
        attach(campaignOf(brand), "youth01", youth = true)

        assertThat(gates.cashMissionRefusal(campaign.id!!)).isNull()
    }

    @Test
    fun `the launch clashes only on a youth event and a money mission together`() {
        attach(campaign, "youth01", youth = true)

        assertThat(gates.youthMoneyClash(campaign.id!!)).isFalse()

        mission(campaign, MissionTemplate.BRAND_QUIZ)

        assertThat(gates.youthMoneyClash(campaign.id!!)).isFalse()

        mission(campaign, MissionTemplate.FINISH_EVENT, tournamentId = "youth01")

        assertThat(gates.youthMoneyClash(campaign.id!!)).isTrue()

        val noYouth = campaignOf(brand)

        attach(noYouth, "casual01")
        mission(noYouth, MissionTemplate.SOLVE_PUZZLE)

        assertThat(gates.youthMoneyClash(noYouth.id!!)).isFalse()
    }

    @Test
    fun `candidate events are refused one by one, and only the youth ones`() {
        // What the event picker sends as `blockedReason` and what attaching
        // refuses on: one answer per event, never for an event not for juniors.
        val candidates = listOf(row("youth01", youth = true), row("casual01"), row("youth02", youth = true))

        assertThat(gates.eventRefusals(brand, campaign.id, candidates)).isEmpty()

        mission(campaign, MissionTemplate.SOLVE_PUZZLE)

        assertThat(gates.eventRefusals(brand, campaign.id, candidates)).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "youth01" to SponsorGateRefusal.YOUTH_MONEY_MISSION,
                "youth02" to SponsorGateRefusal.YOUTH_MONEY_MISSION,
            ),
        )
        assertThat(gates.eventRefusals(brand(SponsorCategory.ALCOHOL), campaignId = null, candidates))
            .containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    "youth01" to SponsorGateRefusal.YOUTH_CATEGORY,
                    "youth02" to SponsorGateRefusal.YOUTH_CATEGORY,
                ),
            )
    }

    private fun brand(category: SponsorCategory): Sponsor =
        sponsors.save(
            Sponsor(
                slug = "brand${sponsors.all().size + 1}",
                name = "BRAND",
                category = category,
                status = SponsorStatus.VERIFIED,
            ),
        )

    private fun campaignOf(sponsor: Sponsor): SponsorCampaign =
        campaigns.save(SponsorCampaign(sponsor = sponsor, name = "Juniors", missionBudget = BigDecimal("500")))

    private fun attach(
        campaign: SponsorCampaign,
        tournamentId: String,
        youth: Boolean = false,
    ) {
        campaignEvents.save(SponsorCampaignEvent(campaign = campaign, tournamentId = tournamentId))

        if (youth) youthEvents.add(tournamentId)
    }

    private fun mission(
        campaign: SponsorCampaign,
        template: MissionTemplate,
        tournamentId: String? = null,
    ): SponsorMission =
        missions.save(
            SponsorMission(
                campaign = campaign,
                tournamentId = tournamentId,
                template = template,
                rewardType = template.rewardType,
                rewardAmount = if (template.paysCode) BigDecimal.ZERO else BigDecimal("2"),
                totalBudget = if (template.paysCode) BigDecimal.ZERO else BigDecimal("100"),
            ),
        )

    private fun row(
        id: String,
        youth: Boolean = false,
    ) = SponsorTournamentRow(
        id = id,
        name = "Juniors Open",
        slug = id,
        speed = Speed.BLITZ,
        timeBaseMs = 180_000,
        timeIncrementMs = 0,
        startsAt = Instant.parse("2026-11-01T18:00:00Z"),
        endsAt = Instant.parse("2026-11-01T19:00:00Z"),
        status = TournamentStatus.SCHEDULED,
        youth = youth,
        eventClass = if (youth) EventClass.YOUTH else EventClass.RATED,
        entrants = 0,
        pool = BigDecimal.ZERO,
        sponsorBoost = BigDecimal.ZERO,
        winnerNickname = null,
        winnerAvatarUrl = null,
    )
}
