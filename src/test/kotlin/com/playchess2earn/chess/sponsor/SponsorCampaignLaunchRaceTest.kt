package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignUpdateDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionCreateDto
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

/**
 * A launch racing the other writers of a draft (EG-606).
 *
 * The launch read the campaign without the brand's row lock every other
 * campaign writer takes first. The campaign has no version, so each save
 * writes back every column it read: status, who funded it, when. A cancel
 * that read the draft before the launch committed saved CANCELLED with
 * nobody as the funder, skipped the settlement for want of one, and left the
 * launch's hold under the campaign for good; the other way round, the launch
 * brought a cancelled campaign back to life holding money. An edit wrote the
 * draft back over a launched campaign whose missions were already paying, and
 * a mission bought or taken out at that moment was a draft mission in a live
 * campaign, or one gone from it.
 *
 * Against Postgres, with brand money on and the real escrow underneath,
 * because the claims are about the rows and the hold: the services run under
 * their own `@Transactional` through the proxy Spring would put around them.
 * The race is pinned as the other race tests are: the launch does its work
 * and holds its transaction until the rival is parked behind a lock or done.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SponsorCampaignLaunchRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var members: SponsorMemberRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var campaignEvents: SponsorCampaignEventRepository

    @Autowired private lateinit var missions: SponsorMissionRepository

    @Autowired private lateinit var settlements: SponsorSettlementRepository

    @Autowired private lateinit var claims: SponsorMissionClaimRepository

    @Autowired private lateinit var codes: SponsorPromoCodeRepository

    @Autowired private lateinit var audit: SponsorAuditEventRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    private lateinit var campaignService: SponsorCampaignService
    private lateinit var missionService: MissionService
    private lateinit var owner: User
    private lateinit var brand: Sponsor

    @BeforeEach
    fun setUp() {
        owner = users.save(User(email = "eg606-owner@example.com", nickname = "eg606owner", roles = listOf(UserRole.USER)))
        brand = sponsors.save(Sponsor(slug = SLUG, name = "EG606", status = SponsorStatus.VERIFIED))
        members.save(SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER, isBilling = true))
        balances.save(UserBalance(user = owner, availableAmount = BigDecimal("1000.00")))

        val money = MoneyService(balances, ledger, MoneyProperties(enforce = true))
        val tournaments = mock(TournamentQueryService::class.java)
        val guard = SponsorGuard(sponsors, members)
        val gates = SponsorGates(missions, campaignEvents, tournaments)

        missionService =
            transactional(
                MissionService(
                    sponsorRepository = sponsors,
                    missionRepository = missions,
                    claimRepository = claims,
                    promoCodeRepository = codes,
                    quizRepository = FakeSponsorQuizRepository(),
                    campaignRepository = campaigns,
                    campaignEventRepository = campaignEvents,
                    userRepository = users,
                    guard = guard,
                    gates = gates,
                    catalog = MissionCatalog(SponsorProperties(enforce = true)),
                    resolver = mock(MissionCandidateResolver::class.java),
                    moneyService = money,
                    properties = SponsorProperties(enforce = true),
                    moneyProperties = MoneyProperties(enforce = true),
                    clock = Clock.systemUTC(),
                    eventPublisher = ApplicationEventPublisher {},
                    fundThrottle = openFundWindow(),
                ),
                transactionManager,
            )

        campaignService =
            transactional(
                SponsorCampaignService(
                    sponsorRepository = sponsors,
                    campaignRepository = campaigns,
                    campaignEventRepository = campaignEvents,
                    missionRepository = missions,
                    missionService = missionService,
                    quizService = mock(SponsorQuizService::class.java),
                    memberRepository = members,
                    settlementRepository = settlements,
                    auditRepository = audit,
                    moneyService = money,
                    guard = guard,
                    gates = gates,
                    mapper = SponsorMapper(),
                    tournamentQueryService = tournaments,
                    properties = SponsorProperties(enforce = true),
                    moneyProperties = MoneyProperties(enforce = true),
                ),
                transactionManager,
            )
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        jdbc.update(
            "delete from sponsor_mission_claims where mission_id in " +
                "(select m.id from sponsor_missions m join sponsor_campaigns c on c.id = m.campaign_id where c.sponsor_id = ?)",
            brand.id,
        )
        jdbc.update("delete from sponsor_missions where campaign_id in (select id from sponsor_campaigns where sponsor_id = ?)", brand.id)
        jdbc.update("delete from sponsor_campaigns where sponsor_id = ?", brand.id)
        jdbc.update("delete from sponsor_audit_events where sponsor_id = ?", brand.id)
        jdbc.update("delete from sponsor_members where sponsor_id = ?", brand.id)
        jdbc.update("delete from sponsors where id = ?", brand.id)
        jdbc.update("delete from balance_transactions where user_id = ?", owner.id)
        jdbc.update("delete from user_balances where user_id = ?", owner.id)
        users.delete(owner)
    }

    @Test
    fun `a launch and a cancel at once end cancelled with nothing held, or live with exactly one hold`() {
        val draft = draftWithMission()

        val race =
            race(
                first = { campaignService.launch(SLUG, owner.id!!, draft) },
                rival = { campaignService.cancel(SLUG, owner.id!!, draft) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the launch").isNull()

        val status = statusOf(draft)

        assertThat(status).isIn("CANCELLED", "LIVE")

        if (status == "CANCELLED") {
            assertThat(race.rival.exceptionOrNull()).describedAs("the cancel").isNull()
            assertThat(heldUnder(draft)).describedAs("held under the campaign").isEqualByComparingTo("0")
            assertThat(missionStatuses(draft)).containsOnly("ENDED")
        } else {
            assertThat(race.rival.exceptionOrNull()).describedAs("the cancel").isInstanceOf(ApiException::class.java)
            assertThat(heldUnder(draft)).describedAs("held under the campaign").isEqualByComparingTo(launchHold(draft))
            assertThat(reservesUnder(draft)).describedAs("holds taken").isEqualTo(1)
            assertThat(missionStatuses(draft)).containsOnly("ACTIVE")
        }

        // Whatever the end, the billing member's escrow is exactly what the
        // campaign still holds: nothing is left pending under nobody.
        assertThat(pendingOf(owner)).isEqualByComparingTo(heldUnder(draft))
    }

    @Test
    fun `a cancel that answered stays cancelled when a launch comes at the same moment, and nothing is held`() {
        val draft = draftWithMission()

        val race =
            race(
                first = { campaignService.cancel(SLUG, owner.id!!, draft) },
                rival = { campaignService.launch(SLUG, owner.id!!, draft) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the cancel").isNull()
        assertThat((race.rival.exceptionOrNull() as? ApiException)?.statusCode)
            .describedAs("the launch")
            .isEqualTo(HttpStatus.CONFLICT)
        assertThat(statusOf(draft)).isEqualTo("CANCELLED")
        assertThat(heldUnder(draft)).describedAs("held under the campaign").isEqualByComparingTo("0")
        assertThat(pendingOf(owner)).isEqualByComparingTo("0")
    }

    @Test
    fun `an edit made while the campaign is being launched is refused with 409, and the launch keeps its funder and its hold`() {
        val draft = draftWithMission()

        val race =
            race(
                first = { campaignService.launch(SLUG, owner.id!!, draft) },
                rival = {
                    campaignService.update(
                        SLUG,
                        owner.id!!,
                        draft,
                        SponsorCampaignUpdateDto(
                            name = "eg606 renamed",
                            prizeBoostBudget = BigDecimal("500"),
                            missionBudget = BigDecimal("100"),
                        ),
                    )
                },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the launch").isNull()
        assertThat((race.rival.exceptionOrNull() as? ApiException)?.statusCode)
            .describedAs("the edit")
            .isEqualTo(HttpStatus.CONFLICT)
        assertThat(statusOf(draft)).isEqualTo("LIVE")
        assertThat(fundedBy(draft)).isEqualTo(owner.id)
        assertThat(heldUnder(draft)).isEqualByComparingTo(launchHold(draft))
        assertThat(missionStatuses(draft)).containsOnly("ACTIVE")
    }

    @Test
    fun `a mission bought while the campaign is being launched opens with it, or is refused as one of a launched campaign`() {
        val draft = draftWithMission()

        val race =
            race(
                first = { campaignService.launch(SLUG, owner.id!!, draft) },
                rival = { missionService.create(SLUG, owner.id!!, draft, moneyMission()) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the launch").isNull()
        assertThat(statusOf(draft)).isEqualTo("LIVE")

        val refused = race.rival.exceptionOrNull()

        if (refused == null) {
            assertThat(missionStatuses(draft)).describedAs("the missions of the live campaign").containsExactly("ACTIVE", "ACTIVE")
        } else {
            val answer = refused as? ApiException

            assertThat(answer?.statusCode).describedAs("the purchase").isEqualTo(HttpStatus.CONFLICT)
            assertThat(answer?.reason).isEqualTo("A launched campaign's missions are fixed")
            assertThat(missionStatuses(draft)).describedAs("the missions of the live campaign").containsExactly("ACTIVE")
        }
    }

    @Test
    fun `a mission is not taken out of a campaign that is being launched`() {
        val draft = draftWithMission()
        val mission = missions.findAllByCampaignIdOrderByIdAsc(draft).single().id!!

        val race =
            race(
                first = { campaignService.launch(SLUG, owner.id!!, draft) },
                rival = { missionService.delete(SLUG, owner.id!!, draft, mission) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the launch").isNull()
        assertThat((race.rival.exceptionOrNull() as? ApiException)?.statusCode)
            .describedAs("the removal")
            .isEqualTo(HttpStatus.CONFLICT)
        assertThat(missionStatuses(draft)).containsExactly("ACTIVE")
        assertThat(committedMissions(draft)).isEqualByComparingTo(MISSION_BUDGET)
    }

    // ---- Fixtures -------------------------------------------------------

    /** A launchable draft, $1,000 of prize boosts and $100 for missions, holding one money mission. */
    private fun draftWithMission(): Long {
        val draft =
            campaignService
                .create(
                    SLUG,
                    owner.id!!,
                    SponsorCampaignCreateDto(name = "eg606", prizeBoostBudget = BigDecimal("1000"), missionBudget = BigDecimal("100")),
                ).id

        missionService.create(SLUG, owner.id!!, draft, moneyMission())

        return draft
    }

    private fun moneyMission() =
        SponsorMissionCreateDto(template = "SOLVE_PUZZLE", rewardAmount = BigDecimal("2"), totalBudget = MISSION_BUDGET)

    private fun statusOf(campaign: Long): String =
        JdbcTemplate(dataSource).queryForObject("select status from sponsor_campaigns where id = ?", String::class.java, campaign)!!

    private fun fundedBy(campaign: Long): Long? =
        JdbcTemplate(dataSource).queryForObject(
            "select funded_by_user_id from sponsor_campaigns where id = ?",
            Long::class.javaObjectType,
            campaign,
        )

    private fun committedMissions(campaign: Long): BigDecimal =
        JdbcTemplate(dataSource).queryForObject(
            "select committed_missions from sponsor_campaigns where id = ?",
            BigDecimal::class.java,
            campaign,
        )!!

    /** What a launch of [campaign] holds: the fee and the mission budget. */
    private fun launchHold(campaign: Long): BigDecimal =
        JdbcTemplate(dataSource).queryForObject(
            "select fee_amount + mission_budget from sponsor_campaigns where id = ?",
            BigDecimal::class.java,
            campaign,
        )!!

    private fun missionStatuses(campaign: Long): List<String> =
        JdbcTemplate(dataSource).queryForList(
            "select status from sponsor_missions where campaign_id = ? order by id",
            String::class.java,
            campaign,
        )

    /** Still escrowed under the campaign's reference, as the ledger replays it. */
    private fun heldUnder(campaign: Long): BigDecimal =
        JdbcTemplate(dataSource).queryForObject(
            "select coalesce(-sum(amount), 0) from balance_transactions " +
                "where reference_type = ? and reference_id = ? and type in ('GAME_RESERVE', 'GAME_RESERVE_RELEASE')",
            BigDecimal::class.java,
            MoneyService.REF_SPONSORSHIP,
            campaign.toString(),
        )!!

    private fun reservesUnder(campaign: Long): Int =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from balance_transactions where reference_type = ? and reference_id = ? and type = 'GAME_RESERVE'",
            Int::class.java,
            MoneyService.REF_SPONSORSHIP,
            campaign.toString(),
        )!!

    private fun pendingOf(user: User): BigDecimal =
        JdbcTemplate(dataSource).queryForObject(
            "select pending_amount from user_balances where user_id = ?",
            BigDecimal::class.java,
            user.id,
        )!!

    private class Race(
        val first: Result<Any?>,
        val rival: Result<Any?>,
    )

    /**
     * Runs [first] in a transaction of its own and, once it has done its work
     * -- what it wrote flushed, its rows held -- but not committed, [rival] in
     * another. The first commits once the rival is done or parked on a lock:
     * bounded, so a rival that does neither cannot hang the suite.
     */
    private fun race(
        first: () -> Any?,
        rival: () -> Any?,
    ): Race {
        val firstWorked = CountDownLatch(1)
        val rivalDone = AtomicBoolean(false)

        val firstOutcome =
            executor.submit<Any?> {
                inTransaction {
                    first().also {
                        entityManager.flush()
                        firstWorked.countDown()
                        holdUntil { rivalDone.get() || someoneWaitsOnALock() }
                    }
                }
            }

        assertThat(firstWorked.await(10, TimeUnit.SECONDS)).describedAs("the first side did its work").isTrue()

        val rivalOutcome =
            executor.submit<Any?> {
                try {
                    inTransaction { rival() }
                } finally {
                    rivalDone.set(true)
                }
            }

        return Race(
            first = outcome { firstOutcome.get(20, TimeUnit.SECONDS) },
            rival = outcome { rivalOutcome.get(20, TimeUnit.SECONDS) },
        )
    }

    private fun holdUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        while (System.nanoTime() < deadline) {
            if (condition()) return

            Thread.sleep(10)
        }
    }

    private fun someoneWaitsOnALock(): Boolean =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
            Int::class.java,
        )!! > 0

    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private fun outcome(block: () -> Any?): Result<Any?> =
        try {
            Result.success(block())
        } catch (e: ExecutionException) {
            Result.failure(e.cause!!)
        }

    private companion object {
        const val SLUG = "eg606-brand"

        val MISSION_BUDGET = BigDecimal("20.00")
    }
}
