package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.AdditionalAnswers.delegatesTo
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.doAnswer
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
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.sql.DataSource

/**
 * A player withdrawing while the organizer pulls the event (EG-625).
 *
 * `leave` read the player row and released that player's entry without holding
 * the tournament, and `cancel` releases every entrant's escrow through
 * settlement. Neither saw the other: the entry fee came back twice — the
 * ledger over-released, the balance grew by a fee that was never held twice and
 * `pending_amount` went negative — or the two refunds met on the balance row
 * and whichever wrote second died on its optimistic lock, taking a whole
 * cancellation down with it.
 *
 * Against Postgres, with the real escrow underneath, because the claim is about
 * the rows and the hold: `leave`, `cancel` and settlement run under their own
 * `@Transactional` through the proxy Spring would put around them. The class
 * runs outside the ambient `@DataJpaTest` transaction so each request commits
 * in a transaction of its own, as two HTTP requests do.
 *
 * The interleaving is pinned rather than left to the scheduler, as the other
 * race tests pin theirs: the first side does its work and holds its transaction
 * until the rival is done or parked behind a lock.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TournamentLeaveCancelRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var tournaments: TournamentRepository

    @Autowired private lateinit var players: TournamentPlayerRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    /** The thread whose read of the hold opens the window for the rival, in the third test. */
    private val canceller = AtomicReference<Thread?>()

    private val windowOpen = CountDownLatch(1)
    private val rivalDone = AtomicBoolean(false)
    private val windowUsed = AtomicBoolean(false)

    private lateinit var service: TournamentService
    private lateinit var organizer: User
    private lateinit var player: User
    private lateinit var event: Tournament

    @BeforeEach
    fun setUp() {
        organizer = users.save(user("eg625org"))
        player = users.save(user("eg625player"))
        balances.save(UserBalance(user = player, availableAmount = START))

        val money = MoneyService(balances, seamedLedger(), MoneyProperties(enforce = true))
        val resolver = mock(TournamentEntrantResolver::class.java)

        given(resolver.resolve(anyTournament(), anyUser())).willAnswer {
            TournamentEntrant(
                userId = (it.arguments[1] as User).id!!,
                rating = 1500,
                gamesPlayed = 10,
                reputation = 80,
                accountLocked = false,
                bandAllowsTournaments = true,
                balanceCovers = true,
                hasRecordingConsent = true,
            )
        }

        val settlement =
            transactional(
                TournamentSettlementService(
                    tournamentRepository = tournaments,
                    playerRepository = players,
                    moneyService = money,
                    broadcaster = mock(TournamentBroadcaster::class.java),
                    eventPublisher = ApplicationEventPublisher {},
                ),
                transactionManager,
            )

        service =
            transactional(
                TournamentService(
                    tournamentRepository = tournaments,
                    tournamentPlayerRepository = players,
                    tournamentReminderRepository = mock(TournamentReminderRepository::class.java),
                    tournamentEntrantResolver = resolver,
                    moneyService = money,
                    responsibleGuard = mock(ResponsibleGuard::class.java),
                    moneyProperties = MoneyProperties(enforce = true),
                    properties = TournamentProperties(paidEnabled = true),
                    guard = mock(TournamentGuard::class.java),
                    settlementService = settlement,
                    sponsorPort = mock(SponsorPort::class.java),
                ),
                transactionManager,
            )

        event = tournaments.saveAndFlush(paidEvent())

        inTransaction { service.join(player, event.id, inviteToken = null) }

        assertThat(heldUnder(event.id)).describedAs("the entry fee escrowed by the join").isEqualByComparingTo(FEE)
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        jdbc.update("delete from tournament_players where tournament_id = ?", event.id)
        jdbc.update("delete from tournaments where id = ?", event.id)
        jdbc.update("delete from balance_transactions where user_id in (?, ?)", organizer.id, player.id)
        jdbc.update("delete from user_balances where user_id in (?, ?)", organizer.id, player.id)
        users.deleteAll(listOf(organizer, player))
    }

    @Test
    fun `a cancel that lands while a player is leaving refunds the entry once and still cancels the event`() {
        val race =
            race(
                first = { service.leave(player, event.id) },
                rival = { service.cancel(organizer, event.id) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the leave").isNull()
        assertThat(race.rival.exceptionOrNull()).describedAs("the cancel").isNull()

        assertThat(statusOf(event.id)).isEqualTo("CANCELED")
        assertRefundedOnce()
    }

    @Test
    fun `a player leaving an event that has just been cancelled is told it is over, and is not refunded twice`() {
        val race =
            race(
                first = { service.cancel(organizer, event.id) },
                rival = { service.leave(player, event.id) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the cancel").isNull()
        assertThat((race.rival.exceptionOrNull() as? ApiException)?.statusCode)
            .describedAs("the leave")
            .isEqualTo(HttpStatus.CONFLICT)

        assertThat(statusOf(event.id)).isEqualTo("CANCELED")
        assertRefundedOnce()
    }

    /**
     * The window the two refunds actually met in: settlement reads what the
     * event still holds, the player's withdrawal gives the entry back and
     * commits, and settlement then releases the hold it read a moment ago.
     *
     * Pinned inside the read of the hold rather than by the scheduler, because
     * that is the only interleaving in which both refunds commit — the balance
     * row's own version catches the others.
     */
    @Test
    fun `a cancel that read the hold before a leave gave it back releases it once`() {
        val cancelOutcome =
            executor.submit<Any?> {
                canceller.set(Thread.currentThread())

                inTransaction { service.cancel(organizer, event.id) }
            }

        assertThat(windowOpen.await(10, TimeUnit.SECONDS)).describedAs("the cancel read what the event holds").isTrue()

        val leaveOutcome =
            executor.submit<Any?> {
                try {
                    inTransaction { service.leave(player, event.id) }
                } finally {
                    rivalDone.set(true)
                }
            }

        val cancel = outcome { cancelOutcome.get(20, TimeUnit.SECONDS) }
        val leave = outcome { leaveOutcome.get(20, TimeUnit.SECONDS) }

        assertThat(cancel.exceptionOrNull()).describedAs("the cancel").isNull()

        // Either answer is honest — the leave got in before the event was
        // pulled, or it was refused as over. What must not happen is a second
        // refund of the one entry.
        assertThat(leave.exceptionOrNull()).describedAs("the leave").satisfiesAnyOf(
            { assertThat(it).isNull() },
            { assertThat((it as? ApiException)?.statusCode).isEqualTo(HttpStatus.CONFLICT) },
        )

        assertThat(statusOf(event.id)).isEqualTo("CANCELED")
        assertRefundedOnce()
    }

    // ---- Claims ---------------------------------------------------------

    /** The entry fee came back exactly once, by the ledger and by the balance alike. */
    private fun assertRefundedOnce() {
        assertThat(releasesUnder(event.id)).describedAs("releases of the entry").isEqualTo(1)
        assertThat(heldUnder(event.id)).describedAs("still held under the event").isEqualByComparingTo("0")
        assertThat(availableOf(player)).describedAs("the player's available balance").isEqualByComparingTo(START)
        assertThat(pendingOf(player)).describedAs("the player's pending balance").isEqualByComparingTo("0")
    }

    // ---- Fixtures -------------------------------------------------------

    private fun paidEvent() =
        Tournament(
            name = "EG625 Blitz",
            slug = "eg625blitz",
            status = TournamentStatus.SCHEDULED,
            organizer = organizer,
            startsAt = Instant.now().plus(Duration.ofHours(1)),
            endsAt = Instant.now().plus(Duration.ofHours(2)),
            durationMins = 60,
            prizeModel = TournamentPrizeModel.PAID_ENTRY,
            entryFee = FEE,
        )

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    /**
     * The ledger, with a seam in the read of what a reference holds: on the
     * thread running the cancel, and once, it hands the rival the window
     * between that read and the release built on it.
     */
    private fun seamedLedger(): BalanceTransactionRepository {
        val seamed = mock(BalanceTransactionRepository::class.java, delegatesTo<Any>(ledger))

        doAnswer {
            val rows = ledger.findAllByReferenceTypeAndReferenceId(it.getArgument(0), it.getArgument(1))

            if (Thread.currentThread() === canceller.get() && windowUsed.compareAndSet(false, true)) {
                windowOpen.countDown()
                holdUntil { rivalDone.get() || someoneWaitsOnALock() }
            }

            rows
        }.`when`(seamed).findAllByReferenceTypeAndReferenceId(nn(anyString()), nn(anyString()))

        return seamed
    }

    // ---- The race -------------------------------------------------------

    private class Race(
        val first: Result<Any?>,
        val rival: Result<Any?>,
    )

    /**
     * Runs [first] in a transaction of its own and, once it has done its work
     * but not committed, [rival] in another. The first commits when the rival
     * is done or parked on a lock: bounded, so a rival that does neither
     * cannot hang the suite.
     */
    private fun race(
        first: () -> Any?,
        rival: () -> Any?,
    ): Race {
        val firstWorked = CountDownLatch(1)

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

    // ---- Reads ----------------------------------------------------------

    private fun statusOf(tournament: String): String =
        JdbcTemplate(dataSource).queryForObject("select status from tournaments where id = ?", String::class.java, tournament)!!

    /** Still escrowed under the event's reference, as the ledger replays it. */
    private fun heldUnder(tournament: String): BigDecimal =
        JdbcTemplate(dataSource).queryForObject(
            "select coalesce(-sum(amount), 0) from balance_transactions " +
                "where reference_type = ? and reference_id = ? and type in ('GAME_RESERVE', 'GAME_RESERVE_RELEASE')",
            BigDecimal::class.java,
            MoneyService.REF_TOURNAMENT,
            tournament,
        )!!

    private fun releasesUnder(tournament: String): Int =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from balance_transactions " +
                "where reference_type = ? and reference_id = ? and user_id = ? and type = 'GAME_RESERVE_RELEASE'",
            Int::class.java,
            MoneyService.REF_TOURNAMENT,
            tournament,
            player.id,
        )!!

    private fun availableOf(user: User): BigDecimal =
        JdbcTemplate(dataSource).queryForObject(
            "select available_amount from user_balances where user_id = ?",
            BigDecimal::class.java,
            user.id,
        )!!

    private fun pendingOf(user: User): BigDecimal =
        JdbcTemplate(dataSource).queryForObject(
            "select pending_amount from user_balances where user_id = ?",
            BigDecimal::class.java,
            user.id,
        )!!

    private fun anyTournament(): Tournament = nn(org.mockito.ArgumentMatchers.any(Tournament::class.java))

    private fun anyUser(): User = nn(org.mockito.ArgumentMatchers.any(User::class.java))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        val START = BigDecimal("100.00")

        val FEE = BigDecimal("10.00")
    }
}
