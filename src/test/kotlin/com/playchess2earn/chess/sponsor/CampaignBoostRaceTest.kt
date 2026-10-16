package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.tournament.Tournament
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.tournament.TournamentRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.Optional
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/**
 * A sponsor campaign's committed boost under tournaments attached at once
 * (EG-552).
 *
 * `attachEvent` read the campaign, added the new event's boost to
 * `committedBoost` in memory, checked the sum against the budget and saved a
 * whole copy of the row. Two tournaments created on one campaign at once both
 * read the same total, both found room and both wrote total + boost: one
 * boost was lost, the budget read as having room it did not, so later events
 * could be escrowed past it, and the fee was charged on too small a sum. A
 * copy of the campaign read before an event was attached, saved later, put
 * the total back. EG-532 moved the mission budgets to conditional updates the
 * database decides; this is the same fix for the boost.
 *
 * Against Postgres, with the service under its own `@Transactional` through
 * the proxy Spring would put around it.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CampaignBoostRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var campaignEvents: SponsorCampaignEventRepository

    @Autowired private lateinit var tournaments: TournamentRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(EVENTS)

    /** Runs as each attach has read the campaign, before it decides anything. */
    @Volatile private var onRead: () -> Unit = {}

    private lateinit var service: SponsorCampaignService
    private lateinit var owner: User
    private lateinit var brand: Sponsor
    private lateinit var events: List<Tournament>
    private val campaignIds = mutableListOf<Long>()

    @BeforeEach
    fun setUp() {
        owner = users.save(User(email = "eg552-owner@example.com", nickname = "eg552owner", roles = listOf(UserRole.USER)))
        brand = sponsors.save(Sponsor(slug = "eg552-brand", name = "EG552", status = SponsorStatus.VERIFIED))
        events = (1..EVENTS).map { tournaments.save(tournament("eg552-$it")) }

        // The campaign's own repository, with a hook after each read: every
        // attach can be made to have read the campaign before any decides.
        val reading =
            object : SponsorCampaignRepository by campaigns {
                override fun findById(id: Long): Optional<SponsorCampaign> = campaigns.findById(id).also { onRead() }
            }

        service =
            transactional(
                SponsorCampaignService(
                    sponsorRepository = sponsors,
                    campaignRepository = reading,
                    campaignEventRepository = campaignEvents,
                    missionRepository = mock(SponsorMissionRepository::class.java),
                    missionService = mock(MissionService::class.java),
                    quizService = mock(SponsorQuizService::class.java),
                    memberRepository = mock(SponsorMemberRepository::class.java),
                    settlementRepository = mock(SponsorSettlementRepository::class.java),
                    auditRepository = mock(SponsorAuditEventRepository::class.java),
                    moneyService = mock(MoneyService::class.java),
                    guard = mock(SponsorGuard::class.java),
                    gates = mock(SponsorGates::class.java),
                    mapper = SponsorMapper(),
                    tournamentQueryService = mock(TournamentQueryService::class.java),
                    properties = SponsorProperties(enforce = false),
                    moneyProperties = MoneyProperties(enforce = false),
                ),
                transactionManager,
            )
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        campaignIds.forEach {
            jdbc.update("delete from sponsor_campaign_events where campaign_id = ?", it)
            jdbc.update("delete from sponsor_campaigns where id = ?", it)
        }
        jdbc.update("delete from sponsors where id = ?", brand.id)
        tournaments.deleteAll(events)
        users.delete(owner)
    }

    @Test
    fun `six tournaments attached at once to a budget for three attach exactly three, and the campaign commits all three boosts`() {
        val campaign = liveCampaign(budgetFor = 3)

        val attached = attachAtOnce(campaign)

        assertThat(attached.count { it }).`as`("attached").isEqualTo(3)
        assertThat(attached.count { !it }).`as`("refused").isEqualTo(3)
        assertThat(committedBoost(campaign)).isEqualByComparingTo(BOOST.multiply(BigDecimal(3)))
        assertThat(campaignEvents.findAllByCampaignId(campaign)).hasSize(3)
    }

    @Test
    fun `six tournaments attached at once to a budget for all six count every boost`() {
        val campaign = liveCampaign(budgetFor = EVENTS)

        val attached = attachAtOnce(campaign)

        assertThat(attached).`as`("attached").containsOnly(true)
        assertThat(committedBoost(campaign)).isEqualByComparingTo(BOOST.multiply(BigDecimal(EVENTS)))
    }

    @Test
    fun `a copy of the campaign read before a tournament was attached, saved later, keeps the tournament's boost`() {
        val campaign = liveCampaign(budgetFor = 3)
        val stale = campaigns.findById(campaign).get()

        assertThat(service.attachEvent(campaign, events[0].id, BOOST)).isTrue()

        // Every writer of the row saves a whole copy like this one.
        inTransaction { campaigns.save(stale.copy(name = "eg552 renamed")) }

        assertThat(committedBoost(campaign)).isEqualByComparingTo(BOOST)
    }

    @Test
    fun `a tournament the budget can no longer cover is refused and leaves no event behind`() {
        val campaign = liveCampaign(budgetFor = 1)

        assertThat(service.attachEvent(campaign, events[0].id, BOOST)).isTrue()
        assertThat(service.attachEvent(campaign, events[1].id, BOOST)).isFalse()

        assertThat(committedBoost(campaign)).isEqualByComparingTo(BOOST)
        assertThat(campaignEvents.findAllByCampaignId(campaign).map { it.tournamentId }).containsExactly(events[0].id)
    }

    /** Every tournament attached at once, each in a transaction of its own; what each was told. */
    private fun attachAtOnce(campaign: Long): List<Boolean> {
        val barrier = CyclicBarrier(EVENTS)

        // Every attach has read the campaign before any of them decides: the
        // moment the lost update needs.
        onRead = { barrier.await(10, TimeUnit.SECONDS) }

        val outcomes =
            events
                .map { event -> executor.submit<Boolean> { service.attachEvent(campaign, event.id, BOOST) } }
                .map { outcome { it.get(30, TimeUnit.SECONDS) } }

        onRead = {}

        assertThat(outcomes.mapNotNull { it.exceptionOrNull() }).`as`("attaches that threw").isEmpty()

        return outcomes.map { it.getOrThrow() }
    }

    /** A live, funded campaign with a prize-boost budget for [budgetFor] boosts. */
    private fun liveCampaign(budgetFor: Int): Long =
        campaigns
            .save(
                SponsorCampaign(
                    sponsor = brand,
                    name = "eg552",
                    status = SponsorCampaignStatus.LIVE,
                    prizeBoostBudget = BOOST.multiply(BigDecimal(budgetFor)),
                    fundedByUserId = owner.id,
                    fundedAt = Date(),
                ),
            ).id!!
            .also { campaignIds += it }

    private fun tournament(slug: String): Tournament {
        val startsAt = Instant.now().plus(Duration.ofDays(1))

        return Tournament(
            name = slug,
            slug = slug,
            organizer = owner,
            startsAt = startsAt,
            endsAt = startsAt.plus(Duration.ofHours(1)),
            durationMins = 60,
        )
    }

    private fun committedBoost(campaign: Long): BigDecimal =
        JdbcTemplate(dataSource).queryForObject(
            "select committed_boost from sponsor_campaigns where id = ?",
            BigDecimal::class.java,
            campaign,
        )!!

    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private fun <T> outcome(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: ExecutionException) {
            Result.failure(e.cause!!)
        }

    private companion object {
        const val EVENTS = 6
        val BOOST = BigDecimal("50.00")
    }
}
