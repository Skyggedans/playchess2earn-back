package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import java.math.BigDecimal
import java.time.Instant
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
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var claims: FakeSponsorMissionClaimRepository
    private lateinit var codes: FakeSponsorPromoCodeRepository
    private lateinit var users: FakeUserRepository
    private lateinit var money: MoneyService
    private lateinit var resolver: MissionCandidateResolver
    private lateinit var service: MissionService

    private val funder = testUser(1, "m.lindqvist")
    private val player = testUser(2, "a.holm")

    private lateinit var campaign: SponsorCampaign

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        campaigns = FakeSponsorCampaignRepository()
        missions = FakeSponsorMissionRepository()
        claims = FakeSponsorMissionClaimRepository()
        codes = FakeSponsorPromoCodeRepository()
        users = FakeUserRepository()
        money = mock(MoneyService::class.java)
        resolver = mock(MissionCandidateResolver::class.java)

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

        service = MissionService(
            missionRepository = missions,
            claimRepository = claims,
            promoCodeRepository = codes,
            campaignRepository = campaigns,
            userRepository = users,
            guard = SponsorGuard(sponsors, members),
            catalog = MissionCatalog(SponsorProperties(enforce = true)),
            resolver = resolver,
            moneyService = money,
            properties = SponsorProperties(enforce = true),
            moneyProperties = MoneyProperties(enforce = true),
        )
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

    // ---- harness ----------------------------------------------------------

    private fun activeMission(
        template: MissionTemplate,
        threshold: Int = template.defaultThreshold,
        budget: String = "400",
    ): SponsorMission = missions.save(
        SponsorMission(
            campaign = campaign,
            tournamentId = if (template.isEventScoped) TOURNAMENT else null,
            template = template,
            status = SponsorMissionStatus.ACTIVE,
            rewardAmount = BigDecimal("2"),
            threshold = threshold,
            totalBudget = BigDecimal(budget),
            minReputation = 60,
        ),
    )

    private fun finished(gamesPlayed: Int, userId: Long = player.id!!) = MissionSignal(
        kind = MissionSignalKind.TOURNAMENT_FINISHED,
        userId = userId,
        tournamentId = TOURNAMENT,
        value = gamesPlayed,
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
    }
}
