package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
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
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/**
 * A mission claim crossing its campaign's close (EG-624).
 *
 * The two paths wrote the same two row types in opposite orders. A player's
 * [MissionService.claim] marked its own claim row paid and then spent from the
 * mission's budget — claim, then mission. [MissionService.close] ended each
 * mission and then expired the open claims on it — mission, then claim. When
 * the two met, Postgres found the cycle and aborted one side: a 500 for the
 * player, who then had to collect again, or could not collect at all because
 * the campaign had closed in the meantime. No money was lost — the aborted
 * side rolled back whole — but nothing about that is an answer a client can
 * act on.
 *
 * Both tests below cross the two paths deliberately, each side parked between
 * its two writes until the other has taken its first lock. With one order for
 * both there is no cycle to find: one side waits for the other and then reads
 * what it did. With the old order each of them deadlocks.
 *
 * Against Postgres, because a deadlock is the database's own finding and no
 * fake has one. Money is off: what these are about is the order of two row
 * locks, not the escrow underneath.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MissionClaimCloseRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var missions: SponsorMissionRepository

    @Autowired private lateinit var claims: SponsorMissionClaimRepository

    @Autowired private lateinit var codes: SponsorPromoCodeRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(THREADS)

    private val resolver = mock(MissionCandidateResolver::class.java)

    /** Runs once the close has ended a mission, before it expires the claims on it. */
    @Volatile private var onMissionEnded: () -> Unit = {}

    /** Runs once a collected claim's own row has been marked paid. */
    @Volatile private var onClaimPaid: () -> Unit = {}

    private lateinit var service: MissionService
    private lateinit var brand: Sponsor
    private lateinit var campaign: SponsorCampaign
    private lateinit var players: List<User>

    @BeforeEach
    fun setUp() {
        players =
            (1..2).map {
                users.save(User(email = "eg624-p$it@example.com", nickname = "eg624p$it", roles = listOf(UserRole.USER)))
            }
        brand = sponsors.save(Sponsor(slug = "eg624-brand", name = "EG624", status = SponsorStatus.VERIFIED))
        campaign =
            campaigns.save(
                SponsorCampaign(
                    sponsor = brand,
                    name = "eg624",
                    status = SponsorCampaignStatus.LIVE,
                    missionBudget = BigDecimal("100.00"),
                ),
            )

        given(resolver.resolve(anyLong(), any())).willAnswer {
            MissionCandidate(
                userId = it.arguments[0] as Long,
                reputation = 100,
                registeredAt = Instant.parse("2025-01-01T00:00:00Z"),
                isLocked = false,
                hasJoinedEvent = true,
            )
        }

        service =
            transactional(
                MissionService(
                    sponsorRepository = sponsors,
                    missionRepository = LatchedMissions(missions),
                    claimRepository = LatchedClaims(claims),
                    promoCodeRepository = codes,
                    quizRepository = FakeSponsorQuizRepository(),
                    campaignRepository = campaigns,
                    campaignEventRepository = mock(SponsorCampaignEventRepository::class.java),
                    userRepository = users,
                    guard = mock(SponsorGuard::class.java),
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
    fun `a claim collected as the campaign closes around it is refused in words, not aborted as a deadlock`() {
        val mission = activeMission(budgetFor = 2)
        val claim = claimable(mission, players[0]).single()
        val ended = CountDownLatch(1)
        val paid = CountDownLatch(1)

        // The close has the mission's row and waits here for the claim to take
        // its first lock, or to park on one: the crossing the deadlock needs.
        onMissionEnded = {
            ended.countDown()
            holdUntil { paid.count == 0L || someoneWaitsOnALock() }
        }
        onClaimPaid = { paid.countDown() }

        val closing = executor.submit<Any?> { inTransaction { service.close(campaign.id!!) } }

        assertThat(ended.await(10, TimeUnit.SECONDS)).describedAs("the close ended the mission").isTrue()

        val claiming = executor.submit<Any?> { inTransaction { service.claim(players[0].id!!, claim) } }

        val closed = outcome { closing.get(30, TimeUnit.SECONDS) }
        val collected = outcome { claiming.get(30, TimeUnit.SECONDS) }

        assertThat(closed.exceptionOrNull()).describedAs("the close").isNull()

        // A refusal the client can act on, with the status that says so --
        // never the database's own abort, which reaches the player as a 500.
        val refused = collected.exceptionOrNull()

        assertThat(refused).describedAs("the claim").isInstanceOf(ApiException::class.java)
        assertThat((refused as ApiException).statusCode).isEqualTo(HttpStatus.CONFLICT)

        // The claim lapsed with the mission and nothing was paid out of it.
        assertThat(claims.findById(claim).get().state).isEqualTo(MissionClaimState.EXPIRED)
        assertThat(column(mission, "paid")).isEqualByComparingTo(BigDecimal.ZERO)
        assertThat(status(mission)).isEqualTo(SponsorMissionStatus.ENDED.name)
    }

    @Test
    fun `a campaign closing around a claim being collected pays it and leaves it alone`() {
        val mission = activeMission(budgetFor = 2)
        val claim = claimable(mission, players[0], players[1]).first()
        val paid = CountDownLatch(1)

        // The claim has its own row and waits here for the close to park on the
        // mission it is about to spend from: the same crossing, the other way.
        onClaimPaid = {
            paid.countDown()
            holdUntil { someoneWaitsOnALock() }
        }

        val claiming = executor.submit<Any?> { inTransaction { service.claim(players[0].id!!, claim) } }

        assertThat(paid.await(10, TimeUnit.SECONDS)).describedAs("the claim marked its row paid").isTrue()

        val closing = executor.submit<Any?> { inTransaction { service.close(campaign.id!!) } }

        val collected = outcome { claiming.get(30, TimeUnit.SECONDS) }
        val closed = outcome { closing.get(30, TimeUnit.SECONDS) }

        assertThat(collected.exceptionOrNull()).describedAs("the claim").isNull()
        assertThat(closed.exceptionOrNull()).describedAs("the close").isNull()

        // A claim paid a moment before the close counts as paid: its row is
        // left as it is, and only the rest of the budget goes back.
        assertThat(claims.findById(claim).get().state).isEqualTo(MissionClaimState.PAID)
        assertThat(column(mission, "paid")).isEqualByComparingTo(REWARD)
        assertThat(column(mission, "refunded")).isEqualByComparingTo(REWARD)
        assertThat(status(mission)).isEqualTo(SponsorMissionStatus.ENDED.name)
    }

    /** The mission repository the service gets, parked after a mission is ended. */
    private inner class LatchedMissions(
        private val delegate: SponsorMissionRepository,
    ) : SponsorMissionRepository by delegate {
        override fun end(id: Long): Int = delegate.end(id).also { onMissionEnded() }
    }

    /** The claim repository the service gets, parked after a claim is marked paid. */
    private inner class LatchedClaims(
        private val delegate: SponsorMissionClaimRepository,
    ) : SponsorMissionClaimRepository by delegate {
        override fun markPaid(
            id: Long,
            paidAt: Date,
        ): Int = delegate.markPaid(id, paidAt).also { onClaimPaid() }
    }

    /** A live SOLVE_PUZZLE mission paying [REWARD], with a budget for [budgetFor] of them. */
    private fun activeMission(budgetFor: Int): Long =
        missions
            .save(
                SponsorMission(
                    campaign = campaign,
                    template = MissionTemplate.SOLVE_PUZZLE,
                    status = SponsorMissionStatus.ACTIVE,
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

    private fun column(
        mission: Long,
        name: String,
    ): BigDecimal =
        JdbcTemplate(dataSource).queryForObject("select $name from sponsor_missions where id = ?", BigDecimal::class.java, mission)!!

    private fun status(mission: Long): String =
        JdbcTemplate(dataSource).queryForObject("select status from sponsor_missions where id = ?", String::class.java, mission)!!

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
        const val THREADS = 3
        val REWARD = BigDecimal("5.00")
    }
}
