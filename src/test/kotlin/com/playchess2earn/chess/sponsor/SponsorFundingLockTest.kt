package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.tournament.SponsorFundingRefusal
import com.playchess2earn.chess.tournament.SponsorFundingResult
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.sql.DataSource

/**
 * What a refused booking does to the brand's row (EG-628).
 *
 * The brand's row is where everything its team does is serialized: launching a
 * campaign, cancelling one, adding an event, buying a mission and the
 * settlement listener all take it. `resolveFunding` took it before it had
 * decided whether the caller may spend for the brand at all, so any signed-in
 * stranger could name that brand on a create request and hold the row for the
 * length of a refusal — again and again, for as long as they cared to.
 *
 * Against Postgres, because the claim is about a row lock and no fake has one:
 * the refusal runs in a transaction this test holds open, and a rival that
 * wants the same row with a short `lock_timeout` says whether the lock was
 * taken. The funded case is here as the control — it must still park the
 * rival, or this test would pass on a harness that cannot see a lock at all.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SponsorFundingLockTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var members: SponsorMemberRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    private val campaigns = mock(SponsorCampaignService::class.java)

    private lateinit var brand: Sponsor
    private lateinit var owner: User
    private lateinit var stranger: User

    private val campaignId = 4242L

    @BeforeEach
    fun setUp() {
        owner = users.save(User(email = "eg628-owner@example.com", nickname = "eg628owner", roles = listOf(UserRole.USER)))
        stranger = users.save(User(email = "eg628-stranger@example.com", nickname = "eg628stranger", roles = listOf(UserRole.USER)))
        brand = sponsors.save(Sponsor(slug = "eg628-brand", name = "EG628", status = SponsorStatus.VERIFIED))

        members.save(SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER, isBilling = true))

        // The campaign's term covers the event; what this suite is about is
        // the row lock, not the days (EG-627).
        given(campaigns.termCoversEventStarting(anyLong(), anyLong(), nn(any()))).willReturn(true)
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        jdbc.update("delete from sponsor_members where sponsor_id = ?", brand.id)
        jdbc.update("delete from sponsors where id = ?", brand.id)
        users.deleteAll(listOf(owner, stranger))
    }

    private fun adapter() =
        SponsorTournamentAdapter(
            sponsorRepository = sponsors,
            memberRepository = members,
            properties = SponsorProperties(enforce = true),
            moneyProperties = MoneyProperties(enforce = false),
            campaignService = campaigns,
            gates = mock(SponsorGates::class.java),
        )

    @Test
    fun `a booking refused because the caller is nobody to the brand leaves its row free`() {
        val refusal = resolveWhileHoldingTheTransaction(actorUserId = stranger.id!!) { rival ->
            assertThatCode { rival.get(15, TimeUnit.SECONDS) }
                .describedAs("the brand's own team got its row while a stranger was being refused")
                .doesNotThrowAnyException()
        }

        assertThat(refusal).isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun `a booking that is funded holds the brand's row until it commits`() {
        // The control, and EG-605's own guarantee: a campaign booking is
        // serialized against the close that settles the campaign's fee.
        given(campaigns.remainingBudget(brand.id!!, campaignId)).willReturn(BigDecimal("1000"))

        val funded = resolveWhileHoldingTheTransaction(actorUserId = owner.id!!) { rival ->
            assertThatThrownBy { rival.get(15, TimeUnit.SECONDS) }
                .describedAs("the row was free while a funded booking held it")
                .rootCause()
                .hasMessageContaining("canceling statement due to lock timeout")
        }

        assertThat(funded).isInstanceOf(SponsorFundingResult.Funded::class.java)
    }

    /**
     * Resolves a campaign booking for [actorUserId] in a transaction held open
     * until [rival], a `select ... for update` on the brand's row from another
     * connection, has been judged.
     */
    private fun resolveWhileHoldingTheTransaction(
        actorUserId: Long,
        rival: (Future<*>) -> Unit,
    ): SponsorFundingResult {
        val answer = AtomicReference<SponsorFundingResult>()
        val resolved = CountDownLatch(1)
        val judged = CountDownLatch(1)

        val booking =
            executor.submit {
                TransactionTemplate(transactionManager).execute {
                    answer.set(
                        adapter().resolveFunding(
                            sponsorId = brand.id!!,
                            campaignId = campaignId,
                            actorUserId = actorUserId,
                            youth = false,
                            eventStartsAt = Instant.now().plus(Duration.ofDays(1)),
                        ),
                    )
                    resolved.countDown()

                    judged.await(20, TimeUnit.SECONDS)
                }
            }

        assertThat(resolved.await(20, TimeUnit.SECONDS)).isTrue()

        try {
            rival(executor.submit { takeTheBrandsRow() })
        } finally {
            judged.countDown()
        }

        booking.get(20, TimeUnit.SECONDS)

        return answer.get()
    }

    /** A matcher where the parameter is not nullable, as the other suites spell it. */
    private fun <T> nn(value: T?): T = value as T

    /** The brand's row, as every writer of its team takes it, giving up after three seconds. */
    private fun takeTheBrandsRow() {
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            connection.createStatement().use { it.execute("set local lock_timeout = '3s'") }
            connection.prepareStatement("select id from sponsors where id = ? for update").use {
                it.setLong(1, brand.id!!)
                it.executeQuery().use { rows -> assertThat(rows.next()).isTrue() }
            }
            connection.rollback()
        }
    }
}
