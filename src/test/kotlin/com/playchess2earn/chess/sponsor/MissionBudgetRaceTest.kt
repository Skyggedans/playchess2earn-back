package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.SponsorMissionCreateDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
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
import java.time.Instant
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

/**
 * A sponsor mission's budget under concurrent progress and payment (EG-532).
 *
 * The mission had no version and every write merged a whole copy of the row.
 * Two players reaching the bar at once both read `committed`, both found room
 * and both wrote `committed + reward`: one promise was lost, the budget read
 * as having room it did not, and one more player than it could pay was shown
 * a Claim button. Payment had the same shape for `paid`, and the surplus
 * claim then failed on `ck_sponsor_missions_spend` with "That value is already
 * taken". A copy read before the mission ran out, saved later, put it back to
 * ACTIVE. The campaign's `committedMissions` was kept the same way.
 *
 * Against Postgres, with the service under its own `@Transactional` through
 * the proxy Spring would put around it. Money is off: the escrow underneath is
 * its own guard, and these are about the mission's own columns.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MissionBudgetRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var missions: SponsorMissionRepository

    @Autowired private lateinit var claims: SponsorMissionClaimRepository

    @Autowired private lateinit var codes: SponsorPromoCodeRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(PLAYERS)
    private val resolver = mock(MissionCandidateResolver::class.java)
    private val guard = mock(SponsorGuard::class.java)

    /** Runs as each player's progress is about to be judged, once the missions are read. */
    @Volatile private var onResolve: () -> Unit = {}

    private lateinit var service: MissionService
    private lateinit var brand: Sponsor
    private lateinit var campaign: SponsorCampaign
    private lateinit var players: List<User>

    @BeforeEach
    fun setUp() {
        players =
            (1..PLAYERS).map { users.save(User(email = "eg532-p$it@example.com", nickname = "eg532p$it", roles = listOf(UserRole.USER))) }
        brand = sponsors.save(Sponsor(slug = "eg532-brand", name = "EG532", status = SponsorStatus.VERIFIED))
        campaign =
            campaigns.save(
                SponsorCampaign(
                    sponsor = brand,
                    name = "eg532",
                    status = SponsorCampaignStatus.DRAFT,
                    missionBudget = BigDecimal("100.00"),
                ),
            )

        given(resolver.resolve(anyLong(), any())).willAnswer {
            onResolve()

            MissionCandidate(
                userId = it.arguments[0] as Long,
                reputation = 100,
                registeredAt = Instant.parse("2025-01-01T00:00:00Z"),
                isLocked = false,
                hasJoinedEvent = true,
            )
        }
        given(
            guard.require(anyString(), anyLong(), nn(any(SponsorCapability::class.java))),
        ).willReturn(SponsorAccess(brand, mock(SponsorMember::class.java)))

        service =
            transactional(
                MissionService(
                    sponsorRepository = sponsors,
                    missionRepository = missions,
                    claimRepository = claims,
                    promoCodeRepository = codes,
                    quizRepository = FakeSponsorQuizRepository(),
                    campaignRepository = campaigns,
                    campaignEventRepository = mock(SponsorCampaignEventRepository::class.java),
                    userRepository = users,
                    guard = guard,
                    gates = mock(SponsorGates::class.java),
                    catalog = MissionCatalog(SponsorProperties(enforce = true)),
                    resolver = resolver,
                    moneyService = mock(MoneyService::class.java),
                    properties = SponsorProperties(enforce = false),
                    moneyProperties = MoneyProperties(enforce = false),
                    clock = Clock.systemUTC(),
                    eventPublisher = ApplicationEventPublisher {},
                    fundThrottle = openFundWindow(),
                ),
                transactionManager,
            )
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        jdbc.update(
            "delete from sponsor_mission_claims where mission_id in (select id from sponsor_missions where campaign_id = ?)",
            campaign.id,
        )
        jdbc.update("delete from sponsor_missions where campaign_id = ?", campaign.id)
        jdbc.update("delete from sponsor_campaigns where id = ?", campaign.id)
        jdbc.update("delete from sponsors where id = ?", brand.id)
        users.deleteAll(players)
    }

    @Test
    fun `a budget for three rewards and six players reaching the bar at once makes exactly three claimable`() {
        val mission = activeMission(budgetFor = 3)
        val barrier = CyclicBarrier(PLAYERS)

        // Every player's transaction has read the mission before any of them
        // judges its progress: the moment the lost update needs.
        onResolve = { barrier.await(10, TimeUnit.SECONDS) }

        val outcomes =
            players
                .map { player -> executor.submit<Any?> { service.record(solved(player)) } }
                .map { outcome { it.get(30, TimeUnit.SECONDS) } }

        assertThat(outcomes.mapNotNull { it.exceptionOrNull() }).isEmpty()

        assertThat(claimStates(mission)).containsExactlyInAnyOrderEntriesOf(
            mapOf(MissionClaimState.CLAIMABLE to 3, MissionClaimState.ACTIVE to 3),
        )
        assertThat(column(mission, "committed")).isEqualByComparingTo(REWARD.multiply(BigDecimal(3)))
        assertThat(status(mission)).isEqualTo(SponsorMissionStatus.EXHAUSTED.name)
    }

    @Test
    fun `two claims collected at once are both paid, and paid counts both`() {
        val mission = activeMission(budgetFor = 2)
        val (a, b) = claimable(mission, players[0], players[1])

        val race = race(first = { service.claim(players[0].id!!, a) }, rival = { service.claim(players[1].id!!, b) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        assertThat(column(mission, "paid")).isEqualByComparingTo(REWARD.multiply(BigDecimal(2)))
        assertThat(column(mission, "committed")).isEqualByComparingTo(BigDecimal.ZERO)
    }

    @Test
    fun `a claim the budget can no longer cover is refused in words, and nothing is paid twice`() {
        // Two promised on a budget for one: what the lost update used to leave.
        val mission = activeMission(budgetFor = 1)
        val (a, b) = claimable(mission, players[0], players[1])

        val race = race(first = { service.claim(players[0].id!!, a) }, rival = { service.claim(players[1].id!!, b) })

        assertThat(race.first.exceptionOrNull()).isNull()

        val refused = race.rival.exceptionOrNull() as? ApiException

        assertThat(refused?.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(refused?.reason).isEqualTo("This campaign's reward budget is used up")

        assertThat(column(mission, "paid")).isEqualByComparingTo(REWARD)
        assertThat(claims.findById(b).get().state).isEqualTo(MissionClaimState.CLAIMABLE)
    }

    @Test
    fun `a copy of the mission read before it ran out, saved later, leaves it exhausted and its money as it is`() {
        val mission = activeMission(budgetFor = 1)
        val stale = missions.findById(mission).get()

        service.record(solved(players[0]))
        service.record(solved(players[1]))

        assertThat(status(mission)).isEqualTo(SponsorMissionStatus.EXHAUSTED.name)

        // Every writer of the row used to save a whole copy like this one.
        inTransaction {
            missions.save(
                stale.copy(status = SponsorMissionStatus.ACTIVE, committed = BigDecimal.ZERO, paid = BigDecimal.ZERO),
            )
        }

        assertThat(status(mission)).isEqualTo(SponsorMissionStatus.EXHAUSTED.name)
        assertThat(column(mission, "committed")).isEqualByComparingTo(REWARD)
    }

    @Test
    fun `two missions created at once cannot promise the campaign more than it set aside`() {
        val race =
            race(
                first = { service.create(brand.slug, 1L, campaign.id!!, missionOf(budget = "60.00")) },
                rival = { service.create(brand.slug, 1L, campaign.id!!, missionOf(budget = "60.00")) },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat((race.rival.exceptionOrNull() as? ApiException)?.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)

        assertThat(missions.findAllByCampaignIdOrderByIdAsc(campaign.id!!)).hasSize(1)
        assertThat(campaignColumn("committed_missions")).isEqualByComparingTo("60.00")
    }

    @Test
    fun `a copy of the campaign read before a mission was added, saved later, keeps what the mission set aside`() {
        val stale = campaigns.findById(campaign.id!!).get()

        service.create(brand.slug, 1L, campaign.id!!, missionOf(budget = "60.00"))

        inTransaction { campaigns.save(stale.copy(name = "eg532 renamed")) }

        assertThat(campaignColumn("committed_missions")).isEqualByComparingTo("60.00")
    }

    @Test
    fun `closing a campaign ends its missions on their rows as they stand - what was not paid goes back, nothing stays promised`() {
        val mission = activeMission(budgetFor = 3)
        val (a) = claimable(mission, players[0])

        service.claim(players[0].id!!, a)
        claimable(mission, players[1])

        inTransaction { service.close(campaign.id!!) }

        assertThat(status(mission)).isEqualTo(SponsorMissionStatus.ENDED.name)
        assertThat(column(mission, "paid")).isEqualByComparingTo(REWARD)
        assertThat(column(mission, "refunded")).isEqualByComparingTo(REWARD.multiply(BigDecimal(2)))
        assertThat(column(mission, "committed")).isEqualByComparingTo(BigDecimal.ZERO)
    }

    @Test
    fun `launching opens the draft missions and only them`() {
        val draft = activeMission(budgetFor = 1, status = SponsorMissionStatus.DRAFT)
        val exhausted = activeMission(budgetFor = 1, status = SponsorMissionStatus.EXHAUSTED)

        inTransaction { service.activate(campaign.id!!) }

        assertThat(status(draft)).isEqualTo(SponsorMissionStatus.ACTIVE.name)
        assertThat(status(exhausted)).isEqualTo(SponsorMissionStatus.EXHAUSTED.name)
    }

    @Test
    fun `deleting a mission gives back what it set aside`() {
        val created = service.create(brand.slug, 1L, campaign.id!!, missionOf(budget = "60.00"))

        service.delete(brand.slug, 1L, campaign.id!!, created.id)

        assertThat(campaignColumn("committed_missions")).isEqualByComparingTo(BigDecimal.ZERO)
    }

    /** A live SOLVE_PUZZLE mission paying [REWARD], with a budget for [budgetFor] of them. */
    private fun activeMission(
        budgetFor: Int,
        status: SponsorMissionStatus = SponsorMissionStatus.ACTIVE,
    ): Long =
        missions
            .save(
                SponsorMission(
                    campaign = campaign,
                    template = MissionTemplate.SOLVE_PUZZLE,
                    status = status,
                    rewardAmount = REWARD,
                    totalBudget = REWARD.multiply(BigDecimal(budgetFor)),
                ),
            ).id!!

    /** One claimable claim per player, each promised in the mission's `committed`. */
    private fun claimable(
        mission: Long,
        vararg owners: User,
    ): List<Long> {
        val row = missions.findById(mission).get()

        JdbcTemplate(dataSource).update(
            "update sponsor_missions set committed = ? where id = ?",
            REWARD.multiply(BigDecimal(owners.size)),
            mission,
        )

        return owners.map {
            claims
                .save(
                    SponsorMissionClaim(
                        mission = row,
                        userId = it.id!!,
                        period = SponsorMissionClaim.ONCE,
                        state = MissionClaimState.CLAIMABLE,
                        progress = 1,
                        amount = REWARD,
                        becameClaimableAt = Date(),
                    ),
                ).id!!
        }
    }

    private fun solved(player: User) =
        MissionSignal(kind = MissionSignalKind.PUZZLE_SOLVED, userId = player.id!!, value = 1, occurredAt = Instant.now())

    private fun missionOf(budget: String) =
        SponsorMissionCreateDto(
            template = MissionTemplate.SOLVE_PUZZLE.name,
            rewardAmount = REWARD,
            totalBudget = BigDecimal(budget),
        )

    private fun claimStates(mission: Long): Map<MissionClaimState, Int> =
        claims.findAllByMissionId(mission).groupingBy { it.state }.eachCount()

    private fun column(
        mission: Long,
        name: String,
    ): BigDecimal =
        JdbcTemplate(dataSource).queryForObject("select $name from sponsor_missions where id = ?", BigDecimal::class.java, mission)!!

    private fun status(mission: Long): String =
        JdbcTemplate(dataSource).queryForObject("select status from sponsor_missions where id = ?", String::class.java, mission)!!

    private fun campaignColumn(name: String): BigDecimal =
        JdbcTemplate(dataSource).queryForObject("select $name from sponsor_campaigns where id = ?", BigDecimal::class.java, campaign.id)!!

    private class Race(
        val first: Result<Any?>,
        val rival: Result<Any?>,
    )

    /**
     * Runs [first] in a transaction of its own and, once it has done its work
     * but not committed, [rival] in another. The first commits once the rival
     * is done or parked on a lock: bounded, so a rival that does neither
     * cannot hang the suite.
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

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val PLAYERS = 6
        val REWARD = BigDecimal("5.00")
    }
}
