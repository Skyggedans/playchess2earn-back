package com.playchess2earn.chess.sponsor

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.sponsor.dto.CampaignCheckDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignUpdateDto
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
import org.mockito.Mockito.mockingDetails
import java.math.BigDecimal
import java.time.Instant

/**
 * The five compliance gates a campaign's page reads out (EG-605): one row per
 * gate, in gate order, on the detail read only.
 *
 * The draft every test opens is priced so the three sums gate 5 weighs the
 * billing member's balance against are easy to read: prize boosts 20,000 and
 * missions 500 carry a fee of 2,050, so the fee and the missions come to
 * 2,550 and everything to 22,550.
 */
class SponsorCampaignChecksTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var campaignEvents: FakeSponsorCampaignEventRepository
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var money: MoneyService
    private lateinit var tournaments: TournamentQueryService
    private lateinit var service: SponsorCampaignService

    private val clock = MutableClock(Instant.parse("2026-10-16T12:00:00Z"))

    private val owner = testUser(1, "m.lindqvist")

    private lateinit var brand: Sponsor

    /** What the billing member has available; null for no balance row at all. */
    private var balance: BigDecimal? = BigDecimal("1000000")

    /** The tournaments `tournament` would answer are for juniors. */
    private val youthEvents = mutableSetOf<String>()

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        campaignEvents = FakeSponsorCampaignEventRepository()
        campaigns = FakeSponsorCampaignRepository(campaignEvents)
        missions = FakeSponsorMissionRepository()

        // Both ways of asking about the balance answer from the one figure, so
        // the launch blocker and gate 5 see the same money.
        money =
            mock(MoneyService::class.java) { invocation ->
                when (invocation.method.name) {
                    "findBalance" -> balance?.let { UserBalance(user = owner, availableAmount = it) }
                    "hasMoneyOnBalance" -> balance?.let { it >= invocation.arguments[1] as BigDecimal } ?: false
                    else -> RETURNS_DEFAULTS.answer(invocation)
                }
            }

        tournaments =
            mock(TournamentQueryService::class.java) { invocation ->
                when (invocation.method.name) {
                    "anyYouth" -> (invocation.arguments[0] as Collection<*>).any { it in youthEvents }
                    "rowsByIds" -> (invocation.arguments[0] as Collection<*>).map { row(it as String) }
                    else -> RETURNS_DEFAULTS.answer(invocation)
                }
            }

        brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))

        members.save(SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER, isBilling = true))

        service = build()
    }

    private fun build(isMoneyOn: Boolean = true) =
        SponsorCampaignService(
            sponsorRepository = sponsors,
            campaignRepository = campaigns,
            campaignEventRepository = campaignEvents,
            missionRepository = missions,
            missionService = mock(MissionService::class.java),
            quizService = mock(SponsorQuizService::class.java),
            memberRepository = members,
            settlementRepository = FakeSponsorSettlementRepository(),
            auditRepository = FakeSponsorAuditEventRepository(),
            moneyService = money,
            guard = SponsorGuard(sponsors, members),
            gates = SponsorGates(missions, campaignEvents, tournaments),
            mapper = SponsorMapper(),
            tournamentQueryService = tournaments,
            properties = SponsorProperties(enforce = isMoneyOn, platformFeeBps = 1000),
            moneyProperties = MoneyProperties(enforce = isMoneyOn),
            clock = clock,
        )

    private fun draft(): Long =
        service
            .create(
                "nordwing",
                owner.id!!,
                SponsorCampaignCreateDto(
                    name = "Spring arenas",
                    prizeBoostBudget = BigDecimal("20000"),
                    missionBudget = BigDecimal("500"),
                ),
            ).id

    private fun checksOf(id: Long): List<CampaignCheckDto> = service.get("nordwing", owner.id!!, id).checks

    private fun codesOf(id: Long): List<String> = checksOf(id).map { it.code }

    /** The row for [gate], which must be there exactly once. */
    private fun gate(
        id: Long,
        gate: Int,
    ): CampaignCheckDto = checksOf(id).single { it.gate == gate }

    @Test
    fun `a clean draft reads five rows, one per gate in order`() {
        assertThat(checksOf(draft())).containsExactly(
            CampaignCheckDto(gate = 1, status = "PASS", code = "CATEGORY_ALLOWED"),
            CampaignCheckDto(gate = 2, status = "PASS", code = "EVENT_CLASS_OK"),
            CampaignCheckDto(gate = 3, status = "PASS", code = "INTEGRITY_OK"),
            CampaignCheckDto(gate = 4, status = "WARN", code = "WINNERS_OPT_IN"),
            CampaignCheckDto(gate = 5, status = "PASS", code = "ESCROW_COVERED"),
        )
    }

    @Test
    fun `however badly a campaign stands, it still reads one row per gate, in gate order`() {
        // Every gate that can fail, failing at once: a restricted brand, a
        // youth event next to a money mission, and nobody billed.
        sponsors.save(brand.copy(category = SponsorCategory.BETTING))
        members.all().filter { it.isBilling }.forEach { members.save(it.copy(isBilling = false)) }

        val id = draft()

        holdYouthEvent(id)
        holdMoneyMission(id)

        assertThat(checksOf(id).map { it.gate }).containsExactly(1, 2, 3, 4, 5)
        assertThat(checksOf(id).map { it.status }).containsExactly("WARN", "BLOCK", "PASS", "WARN", "BLOCK")
    }

    @ParameterizedTest
    @EnumSource(SponsorCategory::class)
    fun `gate 1 reads the category's policy`(category: SponsorCategory) {
        sponsors.save(brand.copy(category = category))

        val expected =
            when (category.policy) {
                SponsorCategoryPolicy.ALLOWED -> CampaignCheckDto(gate = 1, status = "PASS", code = "CATEGORY_ALLOWED")
                SponsorCategoryPolicy.RESTRICTED -> CampaignCheckDto(gate = 1, status = "WARN", code = "CATEGORY_RESTRICTED")
                SponsorCategoryPolicy.BLOCKED -> CampaignCheckDto(gate = 1, status = "BLOCK", code = "CATEGORY_BLOCKED")
            }

        assertThat(gate(draft(), 1)).isEqualTo(expected)
    }

    @Test
    fun `gate 2 blocks a youth event next to a money mission`() {
        val id = draft()

        holdYouthEvent(id)
        holdMoneyMission(id)

        assertThat(gate(id, 2)).isEqualTo(CampaignCheckDto(gate = 2, status = "BLOCK", code = "YOUTH_MONEY_MISSION"))
    }

    @Test
    fun `gate 2 blocks a youth event under a brand not carried for all ages`() {
        // A RESTRICTED brand a human verified may spend, but not on juniors.
        sponsors.save(brand.copy(category = SponsorCategory.ALCOHOL))

        val id = draft()

        holdYouthEvent(id)

        assertThat(gate(id, 2)).isEqualTo(CampaignCheckDto(gate = 2, status = "BLOCK", code = "YOUTH_CATEGORY"))
    }

    @Test
    fun `gate 2 names the category before the money mission, as gate 2 everywhere does`() {
        // Removing the mission cannot fix the category, so it is told first.
        sponsors.save(brand.copy(category = SponsorCategory.BETTING))

        val id = draft()

        holdYouthEvent(id)
        holdMoneyMission(id)

        assertThat(gate(id, 2).code).isEqualTo("YOUTH_CATEGORY")
    }

    @Test
    fun `gate 2 passes a money mission with no youth event, and a youth event with no money mission`() {
        val moneyOnly = draft()

        holdMoneyMission(moneyOnly)

        val youthOnly = draft()

        holdYouthEvent(youthOnly)
        holdMoneyMission(youthOnly, rewardType = MissionRewardType.PROMO_CODE)

        assertThat(gate(moneyOnly, 2)).isEqualTo(CampaignCheckDto(gate = 2, status = "PASS", code = "EVENT_CLASS_OK"))
        assertThat(gate(youthOnly, 2)).isEqualTo(CampaignCheckDto(gate = 2, status = "PASS", code = "EVENT_CLASS_OK"))
    }

    @Test
    fun `gates 3 and 4 read the same whatever the campaign holds`() {
        // Integrity is a closed set of templates; a winner's consent is asked
        // of each winner, so the brand is always reminded it has to wait.
        val id = draft()

        holdYouthEvent(id)
        holdMoneyMission(id)

        assertThat(gate(id, 3)).isEqualTo(CampaignCheckDto(gate = 3, status = "PASS", code = "INTEGRITY_OK"))
        assertThat(gate(id, 4)).isEqualTo(CampaignCheckDto(gate = 4, status = "WARN", code = "WINNERS_OPT_IN"))
    }

    @Test
    fun `gate 5 passes a draft whose billing member can cover everything, to the cent`() {
        balance = BigDecimal("22550.00")

        assertThat(gate(draft(), 5)).isEqualTo(CampaignCheckDto(gate = 5, status = "PASS", code = "ESCROW_COVERED"))
    }

    @Test
    fun `gate 5 warns when the fee and missions are covered but the prize boosts are not`() {
        // Boosts are held per event as each one is created, not at launch, so
        // this does not stop the launch.
        balance = BigDecimal("22549.99")

        assertThat(gate(draft(), 5)).isEqualTo(CampaignCheckDto(gate = 5, status = "WARN", code = "BOOSTS_NOT_COVERED"))

        balance = BigDecimal("2550.00")

        assertThat(gate(draft(), 5).code).isEqualTo("BOOSTS_NOT_COVERED")
    }

    @Test
    fun `gate 5 blocks a draft whose billing member cannot cover the fee and missions`() {
        balance = BigDecimal("2549.99")

        assertThat(gate(draft(), 5)).isEqualTo(CampaignCheckDto(gate = 5, status = "BLOCK", code = "FEE_NOT_COVERED"))
    }

    @Test
    fun `gate 5 blocks a draft whose billing member has no balance at all`() {
        balance = null

        assertThat(gate(draft(), 5).code).isEqualTo("FEE_NOT_COVERED")
    }

    @Test
    fun `gate 5 and the launch blocker agree on whether the fee and missions are covered`() {
        balance = BigDecimal("2549.99")

        val short = service.get("nordwing", owner.id!!, draft())

        assertThat(short.launchBlockers).contains(SponsorCampaignBlocker.FEE_NOT_COVERED.name)
        assertThat(short.checks.single { it.gate == 5 }.code).isEqualTo("FEE_NOT_COVERED")

        balance = BigDecimal("2550.00")

        val enough = service.get("nordwing", owner.id!!, draft())

        assertThat(enough.launchBlockers).doesNotContain(SponsorCampaignBlocker.FEE_NOT_COVERED.name)
        assertThat(enough.checks.single { it.gate == 5 }.status).isNotEqualTo("BLOCK")
    }

    @Test
    fun `gate 5 reads the billing member's balance once for both sums`() {
        val id = draft()

        val before = callsTo("findBalance")

        checksOf(id)

        assertThat(callsTo("findBalance") - before).isEqualTo(1)
    }

    @Test
    fun `gate 5 blocks a draft nobody is set to be billed for`() {
        members.all().filter { it.isBilling }.forEach { members.save(it.copy(isBilling = false)) }

        assertThat(gate(draft(), 5)).isEqualTo(CampaignCheckDto(gate = 5, status = "BLOCK", code = "NO_BILLING_MEMBER"))
    }

    @Test
    fun `gate 5 says brand money is off before anything else it could say`() {
        service = build(isMoneyOn = false)
        balance = null
        members.all().filter { it.isBilling }.forEach { members.save(it.copy(isBilling = false)) }

        assertThat(gate(draft(), 5)).isEqualTo(CampaignCheckDto(gate = 5, status = "WARN", code = "MONEY_OFF"))
    }

    @Test
    fun `with brand money off a live campaign holds nothing, and gate 5 says so`() {
        service = build(isMoneyOn = false)

        val id = draft()

        service.launch("nordwing", owner.id!!, id)

        assertThat(gate(id, 5).code).isEqualTo("MONEY_OFF")
    }

    @Test
    fun `a live campaign's money is held in escrow, whatever the balance says now`() {
        val id = draft()

        service.launch("nordwing", owner.id!!, id)
        balance = BigDecimal.ZERO

        assertThat(gate(id, 5)).isEqualTo(CampaignCheckDto(gate = 5, status = "PASS", code = "ESCROW_HELD"))
    }

    @Test
    fun `a closed campaign reads its money as held since launch`() {
        val id = draft()

        service.launch("nordwing", owner.id!!, id)
        service.cancel("nordwing", owner.id!!, id)
        balance = BigDecimal.ZERO

        assertThat(gate(id, 5)).isEqualTo(CampaignCheckDto(gate = 5, status = "PASS", code = "ESCROW_HELD"))
    }

    @Test
    fun `a draft cancelled before it was ever launched held nothing, so gate 5 reads it by the draft rules`() {
        // Only a launch funds a campaign; "held since launch" would be untrue
        // of one that never had one.
        val id = draft()

        service.cancel("nordwing", owner.id!!, id)

        assertThat(gate(id, 5)).isEqualTo(CampaignCheckDto(gate = 5, status = "PASS", code = "ESCROW_COVERED"))
    }

    @Test
    fun `the checks travel on the detail read only`() {
        // The list would need a balance per campaign; the writes answer with
        // the row they wrote, and the page reads the detail after them.
        val created =
            service.create(
                "nordwing",
                owner.id!!,
                SponsorCampaignCreateDto(name = "Spring arenas", prizeBoostBudget = BigDecimal("1000")),
            )
        val updated =
            service.update(
                "nordwing",
                owner.id!!,
                created.id,
                SponsorCampaignUpdateDto(name = "Spring arenas", prizeBoostBudget = BigDecimal("2000")),
            )
        val listed = service.list("nordwing", owner.id!!)
        val launched = service.launch("nordwing", owner.id!!, created.id)
        val cancelled = service.cancel("nordwing", owner.id!!, created.id)

        listOf(created, updated, launched, cancelled).forEach { assertThat(it.checks).isEmpty() }
        assertThat(listed).isNotEmpty().allSatisfy { assertThat(it.checks).isEmpty() }
        assertThat(checksOf(created.id)).hasSize(5)
    }

    @Test
    fun `the checks reach the wire as gate, status and code, in gate order`() {
        val json = ObjectMapper().writeValueAsString(service.get("nordwing", owner.id!!, draft()))

        assertThat(json).contains(
            "\"checks\":[" +
                "{\"gate\":1,\"status\":\"PASS\",\"code\":\"CATEGORY_ALLOWED\"}," +
                "{\"gate\":2,\"status\":\"PASS\",\"code\":\"EVENT_CLASS_OK\"}," +
                "{\"gate\":3,\"status\":\"PASS\",\"code\":\"INTEGRITY_OK\"}," +
                "{\"gate\":4,\"status\":\"WARN\",\"code\":\"WINNERS_OPT_IN\"}," +
                "{\"gate\":5,\"status\":\"PASS\",\"code\":\"ESCROW_COVERED\"}" +
                "]",
        )
    }

    @Test
    fun `an empty list of checks reaches the wire as an empty array`() {
        val created: SponsorCampaignDto =
            service.create(
                "nordwing",
                owner.id!!,
                SponsorCampaignCreateDto(name = "Spring arenas", prizeBoostBudget = BigDecimal("1000")),
            )

        assertThat(ObjectMapper().writeValueAsString(created)).contains("\"checks\":[]")
    }

    /** Puts a youth event into the draft [id], at no boost, as the builder attaches it. */
    private fun holdYouthEvent(id: Long) {
        val tournamentId = "youth$id"

        campaignEvents.save(SponsorCampaignEvent(campaign = campaigns.findById(id).get(), tournamentId = tournamentId))
        youthEvents += tournamentId
    }

    /** Puts a mission into the draft [id], a money one unless [rewardType] says otherwise. */
    private fun holdMoneyMission(
        id: Long,
        rewardType: MissionRewardType = MissionRewardType.CASH,
    ) {
        missions.save(
            SponsorMission(
                campaign = campaigns.findById(id).get(),
                template = MissionTemplate.SOLVE_PUZZLE,
                rewardType = rewardType,
                rewardAmount = BigDecimal("2"),
                totalBudget = BigDecimal("100"),
            ),
        )
    }

    private fun callsTo(name: String): Int = mockingDetails(money).invocations.count { it.method.name == name }

    /** What `tournament` answers for [id]: a scheduled event, for juniors when [youthEvents] says so. */
    private fun row(id: String) =
        SponsorTournamentRow(
            id = id,
            name = "Friday Night Blitz",
            slug = "fnb9xk2",
            speed = Speed.BLITZ,
            timeBaseMs = 180_000,
            timeIncrementMs = 0,
            startsAt = Instant.parse("2026-10-24T18:00:00Z"),
            endsAt = Instant.parse("2026-10-24T19:00:00Z"),
            status = TournamentStatus.SCHEDULED,
            youth = id in youthEvents,
            eventClass = if (id in youthEvents) EventClass.YOUTH else EventClass.RATED,
            entrants = 12,
            pool = BigDecimal.ZERO,
            sponsorBoost = BigDecimal.ZERO,
            winnerNickname = null,
            winnerAvatarUrl = null,
        )
}
