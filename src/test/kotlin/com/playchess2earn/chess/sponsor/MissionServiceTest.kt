package com.playchess2earn.chess.sponsor

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.PuzzleSolvedEvent
import com.playchess2earn.chess.shared.event.ReferralActivatedEvent
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.shared.event.TournamentCompletedEvent
import com.playchess2earn.chess.shared.event.modulithEventSerializer
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.sponsor.dto.MissionPushDto
import com.playchess2earn.chess.sponsor.dto.MissionPushKind
import com.playchess2earn.chess.sponsor.dto.SponsorMissionCreateDto
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.User
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.BDDMockito.given
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Date

/**
 * Progress and payment, and the replays both have to survive.
 *
 * Every event that drives a mission re-publishes. The two things that must
 * hold under that: one afternoon of chess produces one claim however many times
 * the event arrives, and one claim produces one payment however many times the
 * player clicks.
 */
class MissionServiceTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var campaignEvents: FakeSponsorCampaignEventRepository
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var claims: FakeSponsorMissionClaimRepository
    private lateinit var codes: FakeSponsorPromoCodeRepository
    private lateinit var quizzes: FakeSponsorQuizRepository
    private lateinit var users: FakeUserRepository
    private lateinit var money: MoneyService
    private lateinit var resolver: MissionCandidateResolver

    /**
     * Open by default: the throttle is about load, and every other test in
     * here is about what a frame says.
     */
    private lateinit var fundThrottle: MissionFundThrottle
    private lateinit var service: MissionService

    private val clock = MutableClock(Instant.parse("2026-10-08T12:00:00Z"))

    /** Everything the service published, in order. */
    private val published = mutableListOf<Any>()

    /** The tournaments `tournament` would answer are for juniors. */
    private val youthEvents = mutableSetOf<String>()

    private val funder = testUser(1, "m.lindqvist")
    private val player = testUser(2, "a.holm")

    private lateinit var campaign: SponsorCampaign

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        campaigns = FakeSponsorCampaignRepository()
        campaignEvents = FakeSponsorCampaignEventRepository()
        missions = FakeSponsorMissionRepository()
        claims = FakeSponsorMissionClaimRepository()
        codes = FakeSponsorPromoCodeRepository()
        quizzes = FakeSponsorQuizRepository()
        users = FakeUserRepository()
        money = mock(MoneyService::class.java)
        resolver = mock(MissionCandidateResolver::class.java)
        fundThrottle = mock(MissionFundThrottle::class.java)

        given(fundThrottle.isWindowOpen(anyLong())).willReturn(true)

        listOf(funder, player).forEach(users::add)

        given(money.payFromReserve(anyLong(), anyString(), anyString(), nn(any(User::class.java)), nn(any(BigDecimal::class.java)), nn(any(BalanceTxType::class.java)), nn(any(BalanceTxType::class.java))))
            .willReturn(true)

        givenEligible()

        val brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))

        campaign = campaigns.save(
            SponsorCampaign(
                sponsor = brand,
                name = "Spring arenas",
                status = SponsorCampaignStatus.LIVE,
                missionBudget = BigDecimal("400"),
                fundedByUserId = funder.id,
                fundedAt = Date(),
            ),
        )

        val tournaments =
            mock(TournamentQueryService::class.java) { invocation ->
                if (invocation.method.name == "anyYouth") {
                    (invocation.arguments[0] as Collection<*>).any { it in youthEvents }
                } else {
                    RETURNS_DEFAULTS.answer(invocation)
                }
            }

        service = MissionService(
            sponsorRepository = sponsors,
            missionRepository = missions,
            claimRepository = claims,
            promoCodeRepository = codes,
            quizRepository = quizzes,
            campaignRepository = campaigns,
            campaignEventRepository = campaignEvents,
            userRepository = users,
            guard = SponsorGuard(sponsors, members),
            gates = SponsorGates(missions, campaignEvents, tournaments),
            catalog = MissionCatalog(SponsorProperties(enforce = true)),
            resolver = resolver,
            moneyService = money,
            properties = SponsorProperties(enforce = true),
            moneyProperties = MoneyProperties(enforce = true),
            clock = clock,
            eventPublisher = ApplicationEventPublisher { published.add(it) },
            fundThrottle = fundThrottle,
        )
    }

    @Test
    fun `a promise on a code mission tells the holders nothing about a fund it has not got`() {
        // A promo-code mission has no budget behind it — its ceiling is how
        // many codes the brand pasted in — so a FUND frame about it carries
        // 0 of 0, which is not a meter, it is a lie with numbers in it.
        val mission = codeMission(MissionTemplate.FINISH_EVENT)

        // A free code in the pool, so the promise succeeds: an empty pool is
        // genuinely exhausted and that frame is one the holders should get.
        codes.save(SponsorPromoCode(mission = mission, code = "NW-E2E15"))
        holding(mission, OTHER to MissionClaimState.ACTIVE)

        service.record(finished(gamesPlayed = 4))

        assertThat(pushes().filter { it.second.kind == MissionPushKind.FUND }).isEmpty()
        assertThat(pushes().map { it.second.kind }).containsExactly(MissionPushKind.CLAIMABLE)
    }

    @Test
    fun `closing a campaign twice tells the holders once`() {
        // `end` is a conditional update: the second close changes no row, and
        // a frame saying the mission has ended is one the players already got.
        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        holding(mission, OTHER to MissionClaimState.ACTIVE)
        service.record(finished(gamesPlayed = 4))

        service.close(campaign.id!!)
        published.clear()

        service.close(campaign.id!!)

        assertThat(pushes()).isEmpty()
        assertThat(mission.id).isNotNull()
    }

    @Test
    fun `a second promise inside the throttle window sends no fund frame`() {
        // A mission with ten thousand holders sends ten thousand frames every
        // time somebody reaches the bar. The meter is a nice-to-have: it
        // catches up on the next frame that does go out, and the player who
        // reached the bar still hears about their own claim at once.
        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        holding(mission, OTHER to MissionClaimState.ACTIVE)

        given(fundThrottle.isWindowOpen(anyLong())).willReturn(false)

        service.record(finished(gamesPlayed = 4))

        assertThat(pushes().filter { it.second.kind == MissionPushKind.FUND }).isEmpty()
        assertThat(pushes().map { it.second.kind }).containsExactly(MissionPushKind.CLAIMABLE)
    }

    @Test
    fun `a mission that runs out tells the other holders even inside the window`() {
        // Players act on this one: a Claim button that cannot work is worse
        // than a mission that says it is out, so the throttle never applies.
        val mission = activeMission(MissionTemplate.FINISH_EVENT, budget = "2")

        holding(mission, OTHER to MissionClaimState.ACTIVE)
        service.record(finished(gamesPlayed = 4, userId = player.id!!))
        published.clear()

        given(fundThrottle.isWindowOpen(anyLong())).willReturn(false)

        service.record(finished(gamesPlayed = 4, userId = LATECOMER))

        val fund = pushes().filter { it.second.kind == MissionPushKind.FUND }

        assertThat(fund.map { it.first }).containsExactlyInAnyOrder(OTHER, player.id!!)
        fund.forEach { (_, push) -> assertThat(push.exhausted).isTrue() }
    }

    @Test
    fun `a mission that ends tells the holders even inside the window`() {
        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        holding(mission, OTHER to MissionClaimState.ACTIVE)
        service.record(finished(gamesPlayed = 4))
        published.clear()

        given(fundThrottle.isWindowOpen(anyLong())).willReturn(false)

        service.close(campaign.id!!)

        val fund = pushes().filter { it.second.kind == MissionPushKind.FUND }

        assertThat(fund.map { it.first }).containsExactlyInAnyOrder(OTHER, player.id!!)
        fund.forEach { (_, push) -> assertThat(push.ended).isTrue() }
        assertThat(mission.id).isNotNull()
    }

    @Test
    fun `a quiz mission in the cabinet list says where its quiz is in review, whatever the state`() {
        val brand = campaign.sponsor

        members.save(SponsorMember(sponsor = brand, user = funder, role = SponsorRole.OWNER, isBilling = true))

        // One mission per state, and one that has no quiz written yet: the
        // author's blank draft, which the quiz endpoint answers with too.
        val withQuiz =
            SponsorQuizStatus.entries.associateWith { status ->
                val mission = quizMission()

                quizzes.save(SponsorQuiz(mission = mission, title = "About", status = status))

                mission.id!!
            }
        val unwritten = quizMission().id!!

        val listed = service.list("nordwing", funder.id!!, campaign.id!!).associate { it.id to it.quizStatus }

        withQuiz.forEach { (status, id) -> assertThat(listed[id]).isEqualTo(status.name) }
        assertThat(listed[unwritten]).isEqualTo(SponsorQuizStatus.DRAFT.name)
    }

    @Test
    fun `a mission that is not a quiz has no quiz status, even beside one that has`() {
        val brand = campaign.sponsor

        members.save(SponsorMember(sponsor = brand, user = funder, role = SponsorRole.OWNER, isBilling = true))

        val cash = activeMission(MissionTemplate.SOLVE_PUZZLE)

        quizzes.save(SponsorQuiz(mission = quizMission(), title = "About", status = SponsorQuizStatus.APPROVED))

        val listed = service.list("nordwing", funder.id!!, campaign.id!!).associate { it.id to it.quizStatus }

        assertThat(listed[cash.id]).isNull()
        assertThat(listed.values.filterNotNull()).containsExactly(SponsorQuizStatus.APPROVED.name)
    }

    @Test
    fun `listing a campaign's missions reads their quizzes in one go, not one per mission`() {
        val brand = campaign.sponsor

        members.save(SponsorMember(sponsor = brand, user = funder, role = SponsorRole.OWNER, isBilling = true))
        repeat(3) { quizMission() }

        service.list("nordwing", funder.id!!, campaign.id!!)

        assertThat(quizzes.batchReads).isEqualTo(1)
        assertThat(quizzes.singleReads).isZero()
    }

    @Test
    fun `another brand's campaign is not found when its missions are listed, and nothing of it is read`() {
        // Membership of the brand in the path was checked, then any campaign's
        // missions were read: budgets, rewards and where a quiz stands in
        // review (EG-603). Not found, as everywhere else: the id space is no
        // oracle for what other brands are running.
        members.save(SponsorMember(sponsor = campaign.sponsor, user = funder, role = SponsorRole.OWNER, isBilling = true))

        val other = sponsors.save(Sponsor(slug = "skyline", name = "SKYLINE", status = SponsorStatus.VERIFIED))
        val theirs = campaigns.save(SponsorCampaign(sponsor = other, name = "Skyline drive", missionBudget = BigDecimal("400")))

        missions.save(
            SponsorMission(
                campaign = theirs,
                template = MissionTemplate.BRAND_QUIZ,
                rewardType = MissionRewardType.PROMO_CODE,
                rewardAmount = BigDecimal.ZERO,
                totalBudget = BigDecimal.ZERO,
            ),
        )

        assertThatThrownBy { service.list("nordwing", funder.id!!, theirs.id!!) }
            .isInstanceOfSatisfying(ApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
                assertThat(it.reason).isEqualTo("No such campaign")
            }
        assertThat(quizzes.batchReads).isZero()
    }

    @Test
    fun `finishing an event makes the reward claimable`() {
        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        service.record(finished(gamesPlayed = 4))

        val claim = claims.all().single()

        assertThat(claim.state).isEqualTo(MissionClaimState.CLAIMABLE)
        // Finishing is a yes-or-no. Reading the game count here would show a
        // finisher "4 / 1".
        assertThat(claim.progress).isEqualTo(1)
        assertThat(claim.amount).isEqualByComparingTo("2")

        // Reserved at the bar, not at payment.
        assertThat(missions.all().single { it.id == mission.id }.committed).isEqualByComparingTo("2")
    }

    @Test
    fun `the same event three times leaves one claim and one reservation`() {
        // The replay this is all built around: Modulith re-publishes, and an
        // incremented counter would pay twice for one afternoon.
        activeMission(MissionTemplate.FINISH_EVENT)

        repeat(3) { service.record(finished(gamesPlayed = 4)) }

        assertThat(claims.all()).hasSize(1)
        assertThat(missions.all().single().committed).isEqualByComparingTo("2")
    }

    @Test
    fun `progress is a maximum, so an event arriving out of order cannot go backwards`() {
        activeMission(MissionTemplate.PLAY_GAMES, threshold = 5)

        service.record(finished(gamesPlayed = 4))
        service.record(finished(gamesPlayed = 2))

        assertThat(claims.all().single().progress).isEqualTo(4)
        assertThat(claims.all().single().state).isEqualTo(MissionClaimState.ACTIVE)
    }

    @Test
    fun `a bar not yet reached leaves an active claim and reserves nothing`() {
        activeMission(MissionTemplate.PLAY_GAMES, threshold = 5)

        service.record(finished(gamesPlayed = 3))

        assertThat(claims.all().single().state).isEqualTo(MissionClaimState.ACTIVE)
        assertThat(claims.all().single().amount).isEqualByComparingTo("0")
        assertThat(missions.all().single().committed).isEqualByComparingTo("0")
    }

    @Test
    fun `an ineligible player gets no row at all`() {
        // Not a greyed-out one: a farm account must not learn what it is
        // missing.
        givenEligible(isEligible = false)
        activeMission(MissionTemplate.FINISH_EVENT)

        service.record(finished(gamesPlayed = 4))

        assertThat(claims.all()).isEmpty()
    }

    @Test
    fun `a mission whose budget is gone says so instead of promising more`() {
        // Budget for one reward, two finishers. The second is told the mission
        // ended rather than shown a Claim button that cannot work.
        activeMission(MissionTemplate.FINISH_EVENT, budget = "2")

        service.record(finished(gamesPlayed = 4, userId = player.id!!))
        service.record(finished(gamesPlayed = 4, userId = funder.id!!))

        assertThat(claims.all().count { it.state == MissionClaimState.CLAIMABLE }).isEqualTo(1)
        assertThat(missions.all().single().status).isEqualTo(SponsorMissionStatus.EXHAUSTED)
    }

    @Test
    fun `claiming pays out of the campaign's escrow, once`() {
        activeMission(MissionTemplate.FINISH_EVENT)
        service.record(finished(gamesPlayed = 4))

        val claim = claims.all().single()

        service.claim(player.id!!, claim.id!!)

        assertThat(claims.all().single().state).isEqualTo(MissionClaimState.PAID)
        assertThat(missions.all().single().paid).isEqualByComparingTo("2")
        assertThat(missions.all().single().committed).isEqualByComparingTo("0")

        val payment = mockingDetails(money).invocations.single { it.method.name == "payFromReserve" }

        assertThat(payment.arguments[0]).isEqualTo(funder.id)
        assertThat(payment.arguments[1]).isEqualTo(MoneyService.REF_SPONSORSHIP)
        assertThat(payment.arguments[2]).isEqualTo(campaign.id.toString())
    }

    @Test
    fun `a claim locks the mission's row, as the campaign's close does`() {
        // One order for both writers of these two row types (EG-624): the
        // mission first, then the claim rows. Claiming took its own claim row
        // first and reached for the mission's second, and a close crossing it
        // made a cycle Postgres broke by aborting one of them. What the order
        // keeps apart is proved against Postgres in MissionClaimCloseRaceTest.
        activeMission(MissionTemplate.FINISH_EVENT)
        service.record(finished(gamesPlayed = 4))

        val claim = claims.all().single()

        service.claim(player.id!!, claim.id!!)

        assertThat(missions.locked).containsExactly(claim.mission.id)
    }

    @Test
    fun `a second click finds the reward already collected`() {
        activeMission(MissionTemplate.FINISH_EVENT)
        service.record(finished(gamesPlayed = 4))

        val claim = claims.all().single()

        service.claim(player.id!!, claim.id!!)

        assertThatThrownBy { service.claim(player.id!!, claim.id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("not waiting to be collected")

        assertThat(mockingDetails(money).invocations.count { it.method.name == "payFromReserve" }).isEqualTo(1)
    }

    @Test
    fun `somebody else's claim is invisible rather than forbidden`() {
        activeMission(MissionTemplate.FINISH_EVENT)
        service.record(finished(gamesPlayed = 4))

        assertThatThrownBy { service.claim(funder.id!!, claims.all().single().id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("No such claim")
    }

    @Test
    fun `a player who fell below the floor between earning and claiming is refused`() {
        // Paying a farm account because it was clean an hour ago is the same as
        // having had no floor at all.
        activeMission(MissionTemplate.FINISH_EVENT)
        service.record(finished(gamesPlayed = 4))

        givenEligible(isEligible = false)

        assertThatThrownBy { service.claim(player.id!!, claims.all().single().id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("no longer available")
    }

    @Test
    fun `a hold that cannot cover the reward stops the payment`() {
        activeMission(MissionTemplate.FINISH_EVENT)
        service.record(finished(gamesPlayed = 4))

        given(money.payFromReserve(anyLong(), anyString(), anyString(), nn(any(User::class.java)), nn(any(BigDecimal::class.java)), nn(any(BalanceTxType::class.java)), nn(any(BalanceTxType::class.java))))
            .willReturn(false)

        assertThatThrownBy { service.claim(player.id!!, claims.all().single().id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("can no longer cover")
    }

    @Test
    fun `closing a campaign lapses what nobody collected and refunds the rest`() {
        activeMission(MissionTemplate.FINISH_EVENT, budget = "400")
        service.record(finished(gamesPlayed = 4))

        service.close(campaign.id!!)

        assertThat(claims.all().single().state).isEqualTo(MissionClaimState.EXPIRED)

        val mission = missions.all().single()

        assertThat(mission.status).isEqualTo(SponsorMissionStatus.ENDED)
        assertThat(mission.refunded).isEqualByComparingTo("400")
        assertThat(mission.committed).isEqualByComparingTo("0")
    }

    // ---- what players are told (EG-597) -----------------------------------

    @Test
    fun `progress short of the bar tells the player where their claim now stands`() {
        val mission = activeMission(MissionTemplate.PLAY_GAMES, threshold = 5)

        service.record(finished(gamesPlayed = 3))

        val (to, push) = pushes().single()

        assertThat(to).isEqualTo(player.id)
        assertThat(push.kind).isEqualTo(MissionPushKind.PROGRESS)
        assertThat(push.missionId).isEqualTo(mission.id)
        assertThat(push.claim?.claimId).isEqualTo(claims.all().single().id)
        assertThat(push.claim?.state).isEqualTo(MissionClaimState.ACTIVE.name)
        assertThat(push.claim?.progress).isEqualTo(3)
        assertThat(push.fundLeft).isEqualByComparingTo("400")
        assertThat(push.fundTotal).isEqualByComparingTo("400")
        assertThat(push.exhausted).isFalse()
        assertThat(push.ended).isFalse()
    }

    @Test
    fun `reaching the bar tells the player the reward waits for them, with the fund as their own promise left it`() {
        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        service.record(finished(gamesPlayed = 4))

        val (to, push) = pushes().single()

        assertThat(to).isEqualTo(player.id)
        assertThat(push.kind).isEqualTo(MissionPushKind.CLAIMABLE)
        assertThat(push.missionId).isEqualTo(mission.id)
        assertThat(push.claim?.state).isEqualTo(MissionClaimState.CLAIMABLE.name)
        // Off the row after the promise, not off the copy the signal started
        // with: the player's own reward is no longer in the fund.
        assertThat(push.fundLeft).isEqualByComparingTo("398")
        assertThat(push.claim?.fundLeft).isEqualByComparingTo("398")
    }

    @Test
    fun `a promise tells every other holder of an open claim what is left, and nobody else`() {
        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        holding(
            mission,
            OTHER to MissionClaimState.ACTIVE,
            WAITING to MissionClaimState.CLAIMABLE,
            COLLECTED to MissionClaimState.PAID,
            LAPSED to MissionClaimState.EXPIRED,
        )

        service.record(finished(gamesPlayed = 4))

        val fund = pushes().filter { it.second.kind == MissionPushKind.FUND }

        assertThat(fund.map { it.first }).containsExactlyInAnyOrder(OTHER, WAITING)

        fund.forEach { (_, push) ->
            assertThat(push.missionId).isEqualTo(mission.id)
            assertThat(push.claim).isNull()
            assertThat(push.fundLeft).isEqualByComparingTo("398")
            assertThat(push.fundTotal).isEqualByComparingTo("400")
            assertThat(push.exhausted).isFalse()
            assertThat(push.ended).isFalse()
        }

        // The player who reached the bar hears about their own claim only.
        assertThat(pushes().filter { it.first == player.id }.map { it.second.kind })
            .containsExactly(MissionPushKind.CLAIMABLE)
    }

    @Test
    fun `a mission that runs out tells the other holders it is exhausted`() {
        // Budget for one reward: the player takes it, and the latecomer
        // reaching the bar next finds it gone.
        val mission = activeMission(MissionTemplate.FINISH_EVENT, budget = "2")

        holding(mission, OTHER to MissionClaimState.ACTIVE)
        service.record(finished(gamesPlayed = 4, userId = player.id!!))
        published.clear()

        service.record(finished(gamesPlayed = 4, userId = LATECOMER))

        val fund = pushes().filter { it.second.kind == MissionPushKind.FUND }

        assertThat(fund.map { it.first }).containsExactlyInAnyOrder(OTHER, player.id!!)

        fund.forEach { (_, push) ->
            assertThat(push.missionId).isEqualTo(mission.id)
            assertThat(push.claim).isNull()
            assertThat(push.exhausted).isTrue()
            assertThat(push.fundLeft).isEqualByComparingTo("0")
            assertThat(push.ended).isFalse()
        }

        // The latecomer hears it on their own claim, short of the reward.
        val own = pushes().single { it.first == LATECOMER }.second

        assertThat(own.kind).isEqualTo(MissionPushKind.PROGRESS)
        assertThat(own.claim?.state).isEqualTo(MissionClaimState.ACTIVE.name)
        assertThat(own.claim?.exhausted).isTrue()
        assertThat(own.exhausted).isTrue()
    }

    @Test
    fun `closing a campaign tells every holder of an open claim that the mission has ended`() {
        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        holding(mission, OTHER to MissionClaimState.ACTIVE, COLLECTED to MissionClaimState.PAID)
        service.record(finished(gamesPlayed = 4))
        published.clear()

        service.close(campaign.id!!)

        assertThat(pushes().map { it.first }).containsExactlyInAnyOrder(OTHER, player.id!!)

        pushes().forEach { (_, push) ->
            assertThat(push.kind).isEqualTo(MissionPushKind.FUND)
            assertThat(push.missionId).isEqualTo(mission.id)
            assertThat(push.claim).isNull()
            assertThat(push.fundTotal).isEqualByComparingTo("400")
            assertThat(push.ended).isTrue()
        }
    }

    @Test
    fun `collecting tells the player it is paid, and the other holders nothing`() {
        // Paying moves the reward from promised to paid. What is left is what
        // it was, so the others would hear the same numbers again.
        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        holding(mission, OTHER to MissionClaimState.ACTIVE)
        service.record(finished(gamesPlayed = 4))
        published.clear()

        service.claim(player.id!!, claims.all().single { it.userId == player.id }.id!!)

        val (to, push) = pushes().single()

        assertThat(to).isEqualTo(player.id)
        assertThat(push.kind).isEqualTo(MissionPushKind.PAID)
        assertThat(push.missionId).isEqualTo(mission.id)
        assertThat(push.claim?.state).isEqualTo(MissionClaimState.PAID.name)
        assertThat(push.fundLeft).isEqualByComparingTo("398")
        assertThat(push.claim?.fundLeft).isEqualByComparingTo("398")
    }

    // ---- credited: whether a PAID claim moved anything (EG-597) -----------

    @Test
    fun `a claim paid out of the campaign's escrow says it was credited, on the answer and on the PAID frame`() {
        activeMission(MissionTemplate.FINISH_EVENT)
        service.record(finished(gamesPlayed = 4))
        published.clear()

        val paid = service.claim(player.id!!, claims.all().single().id!!)

        assertThat(creditedOn(paid)).describedAs("the answer").isTrue()
        assertThat(creditedOn(pushes().single().second.claim)).describedAs("the PAID frame").isTrue()
    }

    @Test
    fun `with brand money off a claim is marked paid but says nothing was credited, on the answer and on the PAID frame`() {
        // The player must not be told "+N to your balance" over money that
        // never moved: nothing is held for the campaign, and nothing is paid.
        val unfunded = build(isMoneyOn = false)

        activeMission(MissionTemplate.FINISH_EVENT)
        unfunded.record(finished(gamesPlayed = 4))
        published.clear()

        val paid = unfunded.claim(player.id!!, claims.all().single().id!!)

        assertThat(paid.state).isEqualTo(MissionClaimState.PAID.name)
        assertThat(creditedOn(paid)).describedAs("the answer").isFalse()
        assertThat(pushes().single().second.kind).isEqualTo(MissionPushKind.PAID)
        assertThat(creditedOn(pushes().single().second.claim)).describedAs("the PAID frame").isFalse()
        assertThat(mockingDetails(money).invocations.none { it.method.name == "payFromReserve" }).isTrue()
    }

    @Test
    fun `a code handed out is credited, whatever the money switches say`() {
        val mission =
            missions.save(
                SponsorMission(
                    campaign = campaign,
                    template = MissionTemplate.BRAND_QUIZ,
                    status = SponsorMissionStatus.ACTIVE,
                    rewardType = MissionRewardType.PROMO_CODE,
                    rewardAmount = BigDecimal.ZERO,
                    totalBudget = BigDecimal.ZERO,
                ),
            )

        codes.save(SponsorPromoCode(mission = mission, code = "NW-E2E15"))

        val claim =
            claims.save(
                SponsorMissionClaim(
                    mission = mission,
                    userId = player.id!!,
                    period = SponsorMissionClaim.ONCE,
                    state = MissionClaimState.CLAIMABLE,
                    progress = 1,
                ),
            )

        val paid = build(isMoneyOn = false).claim(player.id!!, claim.id!!)

        assertThat(paid.rewardCode).isEqualTo("NW-E2E15")
        assertThat(creditedOn(paid)).isTrue()
    }

    @Test
    fun `what a player reads back, and the frames before payment, never say credited`() {
        activeMission(MissionTemplate.FINISH_EVENT)
        service.record(finished(gamesPlayed = 4))

        assertThat(creditedOn(pushes().single().second.claim)).describedAs("the CLAIMABLE frame").isFalse()
        assertThat(creditedOn(service.openClaims(player.id!!).single())).describedAs("the list").isFalse()

        service.claim(player.id!!, claims.all().single().id!!)

        // A paid claim is no longer open; the one read that still shows it
        // carries no credit either.
        assertThat(service.openClaims(player.id!!)).isEmpty()
    }

    @Test
    fun `a claim refused once marked paid tells nobody anything`() {
        // The refusal rolls the claim back to CLAIMABLE; a PAID frame sent
        // before it would announce a payment that never happened.
        activeMission(MissionTemplate.FINISH_EVENT)
        service.record(finished(gamesPlayed = 4))
        published.clear()

        given(money.payFromReserve(anyLong(), anyString(), anyString(), nn(any(User::class.java)), nn(any(BigDecimal::class.java)), nn(any(BalanceTxType::class.java)), nn(any(BalanceTxType::class.java))))
            .willReturn(false)

        assertThatThrownBy { service.claim(player.id!!, claims.all().single().id!!) }
            .isInstanceOf(ApiException::class.java)

        assertThat(published).isEmpty()
    }

    @Test
    fun `a signal that moves nothing tells nobody anything`() {
        val mission = activeMission(MissionTemplate.PLAY_GAMES, threshold = 5)

        holding(mission, OTHER to MissionClaimState.ACTIVE)
        service.record(finished(gamesPlayed = 3))
        published.clear()

        // The same count again, then a lower one arriving late.
        service.record(finished(gamesPlayed = 3))
        service.record(finished(gamesPlayed = 2))

        assertThat(published).isEmpty()
    }

    @Test
    fun `a reward already waiting is told nothing more when its event comes again`() {
        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        holding(mission, OTHER to MissionClaimState.ACTIVE)
        service.record(finished(gamesPlayed = 4))
        published.clear()

        service.record(finished(gamesPlayed = 4))

        assertThat(published).isEmpty()
    }

    @Test
    fun `an ineligible player's signal tells nobody anything`() {
        givenEligible(isEligible = false)

        val mission = activeMission(MissionTemplate.FINISH_EVENT)

        holding(mission, OTHER to MissionClaimState.ACTIVE)

        service.record(finished(gamesPlayed = 4))

        assertThat(published).isEmpty()
    }

    // ---- late and repeated deliveries (EG-545) ----------------------------

    @ParameterizedTest
    @EnumSource(Source::class)
    fun `an event delivered after midnight counts for the day it happened`(source: Source) {
        // Done at 23:59:30, delivered at 00:04. A resubmitted publication is at
        // least five minutes late (EG-510), so this is any night, not a corner.
        activeMission(source.template, capPerDay = 1)
        clock.now = Instant.parse("2026-10-09T00:04:00Z")

        deliver(source, HAPPENED)

        val claim = claims.all().single()

        assertThat(claim.period).isEqualTo(LocalDate.parse("2026-10-08"))
        assertThat(claim.state).isEqualTo(MissionClaimState.CLAIMABLE)
    }

    @ParameterizedTest
    @EnumSource(Source::class)
    fun `the same event delivered again after midnight pays nothing more`(source: Source) {
        // The first run committed and the player collected. The replica stopped
        // before Modulith marked the publication complete, so EG-510 runs it
        // again, on the other side of midnight.
        activeMission(source.template, capPerDay = 1)

        clock.now = Instant.parse("2026-10-08T23:59:31Z")
        deliver(source, HAPPENED)
        service.claim(player.id!!, claims.all().single().id!!)

        clock.now = Instant.parse("2026-10-09T00:09:00Z")
        deliver(source, HAPPENED)

        assertThat(claims.all()).hasSize(1)
        assertThat(missions.all().single().committed).isEqualByComparingTo("0")
        assertThat(mockingDetails(money).invocations.count { it.method.name == "payFromReserve" }).isEqualTo(1)
    }

    @Test
    fun `a mission with no daily cap keeps its one claim, whenever the event arrives`() {
        activeMission(MissionTemplate.FINISH_EVENT)

        clock.now = Instant.parse("2026-10-08T23:59:31Z")
        deliver(Source.TOURNAMENT, HAPPENED)
        clock.now = Instant.parse("2026-10-09T00:09:00Z")
        deliver(Source.TOURNAMENT, HAPPENED)

        assertThat(claims.all().single().period).isEqualTo(SponsorMissionClaim.ONCE)
        assertThat(missions.all().single().committed).isEqualByComparingTo("2")
    }

    @ParameterizedTest
    @EnumSource(Source::class)
    fun `a publication stored before occurredAt existed counts on the day it is delivered, with a WARN`(source: Source) {
        // Nothing better is known about when it happened: delivery is what every
        // such publication was keyed by until now. The WARN is how anybody
        // finds out that one was.
        activeMission(source.template, capPerDay = 1)
        clock.now = Instant.parse("2026-10-09T00:04:00Z")

        val warnings =
            warningsFrom(source.listener) {
                deliver(modulithEventSerializer().deserialize(source.storedBeforeOccurredAt, source.type))
            }

        assertThat(claims.all().single().period).isEqualTo(LocalDate.parse("2026-10-09"))
        assertThat(warnings).hasSize(1)
    }

    // ---- gate 2: no money mission beside a youth event (EG-602) -----------

    @Test
    fun `a money mission cannot be bought for a campaign that holds a youth event`() {
        val draft = draftHolding("youth01", youth = true)

        assertThatThrownBy { service.create("nordwing", funder.id!!, draft.id!!, cashMission()) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT)
                assertThat(it.code).isEqualTo(ApiErrorCode.SPONSOR_YOUTH_MONEY_MISSION)
            }

        // Refused before the budget is set aside: nothing to give back.
        assertThat(missions.all()).isEmpty()
        assertThat(campaigns.findById(draft.id!!).get().committedMissions).isEqualByComparingTo("0")
    }

    @Test
    fun `a code mission can still be bought for a campaign that holds a youth event`() {
        val draft = draftHolding("youth01", youth = true)

        val created =
            service.create(
                "nordwing",
                funder.id!!,
                draft.id!!,
                SponsorMissionCreateDto(template = MissionTemplate.BRAND_QUIZ.name, promoCodes = listOf("NW-1", "NW-2")),
            )

        assertThat(created.rewardType).isEqualTo(MissionRewardType.PROMO_CODE.name)
        assertThat(missions.all()).hasSize(1)
    }

    @Test
    fun `a money mission is bought as before when no event of the campaign is for juniors`() {
        val draft = draftHolding("casual01")

        service.create("nordwing", funder.id!!, draft.id!!, cashMission())

        assertThat(missions.all()).singleElement().satisfies({
            assertThat(it.rewardType).isEqualTo(MissionRewardType.CASH)
        })
    }

    // ---- an event-scoped mission names an event of its campaign (EG-603) --

    @Test
    fun `an event-scoped mission naming an event in no campaign is refused with 400`() {
        val draft = draftHolding("casual01")

        assertThatThrownBy { service.create("nordwing", funder.id!!, draft.id!!, eventMission("elsewhere01")) }
            .isInstanceOfSatisfying(ApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(it).isNotInstanceOf(CodedApiException::class.java)
            }
            .hasMessageContaining("That event is not in this campaign")

        // Refused before the budget is set aside: nothing to give back.
        assertThat(missions.all()).isEmpty()
        assertThat(campaigns.findById(draft.id!!).get().committedMissions).isEqualByComparingTo("0")
    }

    @Test
    fun `an event of another campaign of the same brand is not this campaign's`() {
        val draft = draftHolding("casual01")
        val other = draftHolding("other01")

        assertThatThrownBy { service.create("nordwing", funder.id!!, draft.id!!, eventMission("other01")) }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST) }
            .hasMessageContaining("That event is not in this campaign")

        assertThat(service.create("nordwing", funder.id!!, other.id!!, eventMission("other01")).tournamentId)
            .isEqualTo("other01")
    }

    @Test
    fun `an event-scoped mission naming an event of this campaign is bought`() {
        val draft = draftHolding("casual01")

        val created = service.create("nordwing", funder.id!!, draft.id!!, eventMission("casual01"))

        assertThat(created.tournamentId).isEqualTo("casual01")
        assertThat(missions.all().single().tournamentId).isEqualTo("casual01")
    }

    @Test
    fun `buying a mission takes the brand's row lock, as taking an event out of the draft does`() {
        // A removal and a purchase naming the same event at once each saw the
        // other's work undone; what the lock keeps apart is proved against
        // Postgres in SponsorCampaignEventsTest (EG-605).
        val draft = draftHolding("casual01")

        sponsors.locked.clear()
        service.create("nordwing", funder.id!!, draft.id!!, eventMission("casual01"))

        assertThat(sponsors.locked).containsExactly(draft.sponsor.id)
    }

    @Test
    fun `taking a mission out of a draft takes the brand's row lock, as buying one does`() {
        // A removal that read the draft before its launch committed took a
        // mission out of a live campaign (EG-606); what the lock keeps apart
        // is proved against Postgres in SponsorCampaignLaunchRaceTest.
        val draft = draftHolding("casual01")
        val mission = service.create("nordwing", funder.id!!, draft.id!!, eventMission("casual01"))

        sponsors.locked.clear()
        service.delete("nordwing", funder.id!!, draft.id!!, mission.id)

        assertThat(sponsors.locked).containsExactly(draft.sponsor.id)
    }

    // ---- a code mission takes no money, a money mission at least 0.01 (EG-615)

    @Test
    fun `a code mission is bought with no reward and no budget, and holds none`() {
        // What the cabinet sends: the pool is the ceiling, so there is no amount to ask for.
        val draft = draftHolding("casual01")

        val created =
            service.create(
                "nordwing",
                funder.id!!,
                draft.id!!,
                SponsorMissionCreateDto(
                    template = MissionTemplate.BRAND_QUIZ.name,
                    rewardAmount = BigDecimal.ZERO,
                    totalBudget = BigDecimal.ZERO,
                    promoCodes = listOf("NW-1", "NW-2"),
                ),
            )

        assertThat(created.rewardAmount).isEqualByComparingTo("0")
        assertThat(created.totalBudget).isEqualByComparingTo("0")
        assertThat(campaigns.findById(draft.id!!).get().committedMissions).isEqualByComparingTo("0")
    }

    @Test
    fun `a money mission paying nothing, or out of nothing, is refused with 400 and sets nothing aside`() {
        val draft = draftHolding("casual01")

        listOf("0" to "100", "0" to "0", "0.001" to "100").forEach { (reward, budget) ->
            val dto =
                SponsorMissionCreateDto(
                    template = MissionTemplate.SOLVE_PUZZLE.name,
                    rewardAmount = BigDecimal(reward),
                    totalBudget = BigDecimal(budget),
                )

            assertThatThrownBy { service.create("nordwing", funder.id!!, draft.id!!, dto) }
                .isInstanceOfSatisfying(ApiException::class.java) {
                    assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                    assertThat(it.reason).isEqualTo("A money mission's reward and budget must each be at least 0.01")
                }
        }

        assertThat(missions.all()).isEmpty()
        assertThat(campaigns.findById(draft.id!!).get().committedMissions).isEqualByComparingTo("0")
    }

    @Test
    fun `a money mission with no budget behind its reward is refused for the floor, not the ratio`() {
        val draft = draftHolding("casual01")
        val dto =
            SponsorMissionCreateDto(
                template = MissionTemplate.SOLVE_PUZZLE.name,
                rewardAmount = BigDecimal("2"),
                totalBudget = BigDecimal.ZERO,
            )

        assertThatThrownBy { service.create("nordwing", funder.id!!, draft.id!!, dto) }
            .isInstanceOfSatisfying(ApiException::class.java) {
                assertThat(it.reason).isEqualTo("A money mission's reward and budget must each be at least 0.01")
            }
    }

    @Test
    fun `the smallest money mission that can be bought pays a hundredth out of a hundredth`() {
        val draft = draftHolding("casual01")

        val created =
            service.create(
                "nordwing",
                funder.id!!,
                draft.id!!,
                SponsorMissionCreateDto(
                    template = MissionTemplate.SOLVE_PUZZLE.name,
                    rewardAmount = BigDecimal("0.01"),
                    totalBudget = BigDecimal("0.01"),
                ),
            )

        assertThat(created.totalBudget).isEqualByComparingTo("0.01")
        assertThat(campaigns.findById(draft.id!!).get().committedMissions).isEqualByComparingTo("0.01")
    }

    // ---- harness ----------------------------------------------------------

    /**
     * The three events a per-day mission is fed by, the listener each goes to,
     * and the shape Modulith stored each in before they carried `occurredAt`.
     */
    enum class Source(
        val template: MissionTemplate,
        val type: Class<*>,
        val listener: Class<*>,
        val storedBeforeOccurredAt: String,
    ) {
        PUZZLE(
            MissionTemplate.SOLVE_PUZZLE,
            PuzzleSolvedEvent::class.java,
            MissionPlayerListener::class.java,
            """{"userId":2,"dayStreak":1,"isFirstToday":true}""",
        ),
        REFERRAL(
            MissionTemplate.BRING_A_FRIEND,
            ReferralActivatedEvent::class.java,
            MissionPlayerListener::class.java,
            """{"referrerUserId":2,"inviteeUserId":9}""",
        ),
        TOURNAMENT(
            MissionTemplate.FINISH_EVENT,
            TournamentCompletedEvent::class.java,
            MissionTournamentListener::class.java,
            """{"tournamentId":"tourney000001","finishers":{"2":4}}""",
        ),
    }

    private fun deliver(
        source: Source,
        occurredAt: Instant,
    ) {
        val at = occurredAt.toEpochMilli()
        val userId = player.id!!
        val event: Any =
            when (source) {
                Source.PUZZLE -> PuzzleSolvedEvent(userId, dayStreak = 1, isFirstToday = true, occurredAt = at)
                Source.REFERRAL -> ReferralActivatedEvent(userId, inviteeUserId = 9, occurredAt = at)
                Source.TOURNAMENT -> TournamentCompletedEvent(TOURNAMENT, mapOf(userId to 4), occurredAt = at)
            }

        deliver(event)
    }

    /** What Modulith does with a publication: hands its event to the listener. */
    private fun deliver(event: Any) {
        when (event) {
            is PuzzleSolvedEvent -> MissionPlayerListener(service, clock).onPuzzleSolved(event)
            is ReferralActivatedEvent -> MissionPlayerListener(service, clock).onReferralActivated(event)
            is TournamentCompletedEvent -> MissionTournamentListener(service, clock).onTournamentCompleted(event)
            else -> error("Not a mission event: $event")
        }
    }

    private fun warningsFrom(
        owner: Class<*>,
        block: () -> Unit,
    ): List<ILoggingEvent> {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val logger = LoggerFactory.getLogger(owner) as Logger

        logger.addAppender(appender)

        try {
            block()
        } finally {
            logger.detachAppender(appender)
        }

        return appender.list.filter { it.level == Level.WARN }
    }

    /**
     * A draft of the same brand, holding [tournamentId], bought by [funder] as
     * its owner: missions are only ever bought for a draft.
     */
    private fun draftHolding(
        tournamentId: String,
        youth: Boolean = false,
    ): SponsorCampaign {
        val brand = campaign.sponsor

        if (members.findBySponsorIdAndUserId(brand.id!!, funder.id!!) == null) {
            members.save(SponsorMember(sponsor = brand, user = funder, role = SponsorRole.OWNER, isBilling = true))
        }

        val draft = campaigns.save(SponsorCampaign(sponsor = brand, name = "Juniors cup", missionBudget = BigDecimal("400")))

        campaignEvents.save(SponsorCampaignEvent(campaign = draft, tournamentId = tournamentId))

        if (youth) youthEvents.add(tournamentId)

        return draft
    }

    private fun cashMission() =
        SponsorMissionCreateDto(
            template = MissionTemplate.SOLVE_PUZZLE.name,
            rewardAmount = BigDecimal("2"),
            totalBudget = BigDecimal("100"),
        )

    private fun eventMission(tournamentId: String) =
        SponsorMissionCreateDto(
            template = MissionTemplate.FINISH_EVENT.name,
            tournamentId = tournamentId,
            rewardAmount = BigDecimal("2"),
            totalBudget = BigDecimal("100"),
        )

    /** A mission whose reward is a code: finite, and with no budget behind it. */
    private fun codeMission(template: MissionTemplate): SponsorMission = missions.save(
        SponsorMission(
            campaign = campaign,
            tournamentId = if (template.isEventScoped) TOURNAMENT else null,
            template = template,
            status = SponsorMissionStatus.ACTIVE,
            rewardType = MissionRewardType.PROMO_CODE,
            rewardAmount = BigDecimal.ZERO,
            threshold = template.defaultThreshold,
            totalBudget = BigDecimal.ZERO,
            minReputation = 60,
        ),
    )

    private fun quizMission(): SponsorMission = missions.save(
        SponsorMission(
            campaign = campaign,
            template = MissionTemplate.BRAND_QUIZ,
            status = SponsorMissionStatus.ACTIVE,
            rewardType = MissionRewardType.PROMO_CODE,
            rewardAmount = BigDecimal.ZERO,
            totalBudget = BigDecimal.ZERO,
        ),
    )

    private fun activeMission(
        template: MissionTemplate,
        threshold: Int = template.defaultThreshold,
        budget: String = "400",
        capPerDay: Int? = null,
    ): SponsorMission = missions.save(
        SponsorMission(
            campaign = campaign,
            tournamentId = if (template.isEventScoped) TOURNAMENT else null,
            template = template,
            status = SponsorMissionStatus.ACTIVE,
            rewardAmount = BigDecimal("2"),
            threshold = threshold,
            capPerDay = capPerDay,
            totalBudget = BigDecimal(budget),
            minReputation = 60,
        ),
    )

    /** Other players' claims on [mission], one per player, in the states given. */
    private fun holding(
        mission: SponsorMission,
        vararg holders: Pair<Long, MissionClaimState>,
    ) {
        holders.forEach { (userId, state) ->
            claims.save(
                SponsorMissionClaim(
                    mission = mission,
                    userId = userId,
                    period = SponsorMissionClaim.ONCE,
                    state = state,
                    progress = 1,
                ),
            )
        }
    }

    /** The service over the same fakes, with brand money on or off. */
    private fun build(isMoneyOn: Boolean) =
        MissionService(
            sponsorRepository = sponsors,
            missionRepository = missions,
            claimRepository = claims,
            promoCodeRepository = codes,
            quizRepository = quizzes,
            campaignRepository = campaigns,
            campaignEventRepository = campaignEvents,
            userRepository = users,
            guard = SponsorGuard(sponsors, members),
            gates = SponsorGates(missions, campaignEvents, mock(TournamentQueryService::class.java)),
            catalog = MissionCatalog(SponsorProperties(enforce = true)),
            resolver = resolver,
            moneyService = money,
            properties = SponsorProperties(enforce = isMoneyOn),
            moneyProperties = MoneyProperties(enforce = isMoneyOn),
            clock = clock,
            eventPublisher = ApplicationEventPublisher { published.add(it) },
            fundThrottle = fundThrottle,
        )

    /**
     * The `credited` field of [value] as the wire carries it: present, and a
     * JSON boolean, through a bare `ObjectMapper` as the contract asks.
     */
    private fun creditedOn(value: Any?): Boolean {
        val node = ObjectMapper().valueToTree<JsonNode>(value).get("credited")

        assertThat(node).describedAs("the credited field").isNotNull()
        assertThat(node!!.isBoolean).describedAs("credited is a JSON boolean").isTrue()

        return node.booleanValue()
    }

    /** Every frame published so far, as (recipient, frame); nothing else may have been published. */
    private fun pushes(): List<Pair<Long, MissionPushDto>> =
        published.map { event ->
            assertThat(event).isInstanceOf(StompSendToUserEvent::class.java)

            val frame = event as StompSendToUserEvent

            assertThat(frame.destination).isEqualTo("/missions")

            frame.user.toLong() to frame.payload as MissionPushDto
        }

    private fun finished(gamesPlayed: Int, userId: Long = player.id!!) = MissionSignal(
        kind = MissionSignalKind.TOURNAMENT_FINISHED,
        userId = userId,
        tournamentId = TOURNAMENT,
        value = gamesPlayed,
        occurredAt = clock.instant(),
    )

    /**
     * Answers for whoever was asked about, because two different people
     * finishing the same event is the case the budget test turns on.
     */
    private fun givenEligible(isEligible: Boolean = true) {
        org.mockito.Mockito.doAnswer { invocation ->
            candidate(invocation.arguments[0] as Long, isEligible)
        }.`when`(resolver).resolve(anyLong(), org.mockito.ArgumentMatchers.any())
    }

    private fun candidate(userId: Long, isEligible: Boolean) = MissionCandidate(
        userId = userId,
        reputation = if (isEligible) 80 else 10,
        registeredAt = Instant.parse("2020-01-01T00:00:00Z"),
        isLocked = false,
        hasJoinedEvent = true,
    )

    private fun anyLong(): Long = org.mockito.ArgumentMatchers.anyLong()

    private fun anyString(): String = nn(org.mockito.ArgumentMatchers.anyString())

    private fun <T> any(type: Class<T>): T? = org.mockito.ArgumentMatchers.any(type)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val TOURNAMENT = "tourney000001"

        /** Other players holding claims on the same mission, by the state of their claim. */
        const val OTHER = 11L
        const val WAITING = 12L
        const val COLLECTED = 13L
        const val LAPSED = 14L

        /** A player who reaches the bar after the budget is gone. */
        const val LATECOMER = 3L

        /** A puzzle solved, a friend activated, an arena completed: 30 s before midnight. */
        val HAPPENED: Instant = Instant.parse("2026-10-08T23:59:30Z")
    }
}
