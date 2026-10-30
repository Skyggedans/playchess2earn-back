package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.chat.ChatModerationService
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.RoundAnnulmentService
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.rating.RatingHistory
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.rating.UserRating
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.reputation.AccountLockService
import com.playchess2earn.chess.reputation.ChatMuteService
import com.playchess2earn.chess.reputation.ReputationEventRepository
import com.playchess2earn.chess.reputation.ReputationService
import com.playchess2earn.chess.reputation.ReputationSource
import com.playchess2earn.chess.shared.chess.GameCategory
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.event.TribunalVerdictEvent
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.exception.ApiException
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
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

/**
 * The resolution of one tribunal case, by a vote and by the timeout sweep
 * (EG-531).
 *
 * Nothing serialised it. The case had no version and neither path locked its
 * row, so a vote and the sweep (or two votes) each read the case OPEN and
 * the votes as they stood before the other committed:
 *
 * - the last vote and the sweep both resolved it: the verdict applied twice,
 *   or the sweep's "timed out, dismissed" written over the panel's GUILTY with
 *   the penalty standing;
 * - the last two votes each counted the other's as unsealed, and neither
 *   resolved: a fully voted case waited 72 hours for the sweep.
 *
 * And a vote after the case's term was still taken (owner decision 1: it is
 * refused, and the sweep decides).
 *
 * A verdict also wrote the players' rows in the other order from a game's
 * settlement: the accused's users row (the penalty), both balances (the
 * refund), then the victim's users row (the rating credit), where a settlement
 * locks both users rows first. With MONEY_ENFORCE on, a verdict and a
 * settlement of the same two players deadlocked (comment 10316, from EG-508).
 *
 * Against Postgres, with the service under its own `@Transactional` through
 * the proxy Spring would put around it, and pinned as the other race tests
 * are: the first side does its work and holds its transaction until the other
 * is parked behind a lock or done.
 *
 * The panel is five, four of the same choice decide (the defaults). Four
 * votes are sealed before each test, three GUILTY and one NOT_GUILTY, so the
 * fifth decides: GUILTY convicts, and the sweep, which convicts a timed-out
 * case only on four GUILTY, dismisses.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TribunalResolutionRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var cases: TribunalCaseRepository

    @Autowired private lateinit var votes: TribunalVoteRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var refunds: FairPlayRefundRepository

    @Autowired private lateinit var userRatings: UserRatingRepository

    @Autowired private lateinit var history: RatingHistoryRepository

    @Autowired private lateinit var reputationEvents: ReputationEventRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)
    private val verdicts: MutableList<TribunalVerdictEvent> = Collections.synchronizedList(mutableListOf())

    private lateinit var money: MoneyService
    private lateinit var rating: RatingService
    private lateinit var reputation: ReputationService
    private lateinit var victim: User
    private lateinit var accused: User

    /** Runs before the verdict's rating credit to the victim, when set. */
    @Volatile private var beforeCredit: () -> Unit = {}

    @BeforeEach
    fun setUp() {
        money = MoneyService(balances, ledger, MoneyProperties(enforce = true))
        rating = RatingService(userRatings, history, users)
        reputation = ReputationService(users, reputationEvents)

        // The victim first: the lower id, which a settlement locks first.
        victim = player("vic")
        accused = player("acc")
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        jdbc.update(
            "delete from tribunal_votes where case_id in (select id from tribunal_cases where accused_nickname = ?)",
            accused.nickname,
        )
        jdbc.update("delete from fairplay_refunds where offender_user_id = ?", accused.id)
        jdbc.update("delete from tribunal_cases where accused_nickname = ?", accused.nickname)
        listOf("game_rounds", "games").forEach { jdbc.update("delete from $it where ${if (it == "games") "id" else "game_id"} = ?", GAME) }
        jdbc.update("delete from lobby where id in (?, ?)", GAME, LIVE)

        listOf(victim, accused).forEach {
            listOf("balance_transactions", "user_balances", "reputation_events", "rating_history", "user_ratings").forEach { table ->
                jdbc.update("delete from $table where user_id = ?", it.id)
            }
        }

        users.deleteAll(listOf(victim, accused))
    }

    @Test
    fun `the last vote and the sweep at once apply the panel's verdict once, and the sweep backs out`() {
        val case = openCase()

        val race = race(first = { vote(case, "r5", VoteChoice.GUILTY) }, rival = { service().resolveOnTimeout(case) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.getOrNull()).isEqualTo(false)

        assertResolved(case, Verdict.GUILTY, timedOut = false)
        assertThat(penalties(case)).isEqualTo(1)
        assertThat(verdicts.map { it.caseId to it.guilty }).containsExactly(case to true)
    }

    @Test
    fun `the sweep and the last vote at once - the sweep decides, and the vote is told the case is closed`() {
        val case = openCase()

        val race = race(first = { service().resolveOnTimeout(case) }, rival = { vote(case, "r5", VoteChoice.GUILTY) })

        assertThat(race.first.getOrNull()).isEqualTo(true)
        assertThat((race.rival.exceptionOrNull() as? ApiException)?.statusCode).isEqualTo(HttpStatus.CONFLICT)

        assertResolved(case, Verdict.NOT_GUILTY, timedOut = true)
        assertThat(penalties(case)).isZero()
        assertThat(votes.findByCaseIdAndReviewerNickname(case, "r5")!!.sealedAt).isNull()
    }

    @Test
    fun `the last two votes at once resolve the case at once, not at the timeout`() {
        val case = openCase(sealed = listOf(VoteChoice.GUILTY, VoteChoice.GUILTY, VoteChoice.NOT_GUILTY))

        val race = race(first = { vote(case, "r4", VoteChoice.GUILTY) }, rival = { vote(case, "r5", VoteChoice.GUILTY) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        assertResolved(case, Verdict.GUILTY, timedOut = false)
        assertThat(penalties(case)).isEqualTo(1)
        assertThat(verdicts.map { it.caseId to it.guilty }).containsExactly(case to true)
    }

    @Test
    fun `a vote after the case's term is refused, and the case is left to the sweep`() {
        val case = openCase(closesAt = Instant.now().minus(Duration.ofMinutes(1)))

        val refused = runCatching { inTransaction { vote(case, "r5", VoteChoice.GUILTY) } }.exceptionOrNull()

        assertThat((refused as? ApiException)?.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat((refused as? ApiException)?.reason).containsIgnoringCase("closed")
        assertThat(votes.findByCaseIdAndReviewerNickname(case, "r5")!!.sealedAt).isNull()
        assertThat(cases.findById(case).get().status).isEqualTo(CaseStatus.OPEN)
        assertThat(penalties(case)).isZero()
    }

    @Test
    fun `a verdict and a settlement of the same two players at once both go through, with money enforced`() {
        val case = openCase(gameId = GAME, roundNumber = 1)

        settledRoundTheAccusedWon()
        liveBoardBetweenThem()

        val atCredit = CountDownLatch(1)
        val settlementDone = AtomicBoolean(false)

        // The verdict pauses at the victim's rating credit -- its last write,
        // after the penalty and the refund -- until the settlement is parked
        // on a lock or done.
        beforeCredit = {
            atCredit.countDown()
            holdUntil { settlementDone.get() || someoneWaitsOnALock() }
        }

        val verdict = executor.submit<Any?> { inTransaction { vote(case, "r5", VoteChoice.GUILTY) } }

        assertThat(atCredit.await(10, TimeUnit.SECONDS)).describedAs("the verdict reached the victim's credit").isTrue()

        val settlement =
            executor.submit<Any?> {
                try {
                    inTransaction {
                        val white = users.findById(victim.id!!).get()
                        val black = users.findById(accused.id!!).get()

                        rating.settle(white, black, RAPID, scoreWhite = 1.0, gameId = LIVE)
                        money.settle(LIVE, STAKE, white.id!!, black.id!!, winnerUserId = white.id)
                    }
                } finally {
                    settlementDone.set(true)
                }
            }

        val verdictOutcome = outcome { verdict.get(20, TimeUnit.SECONDS) }
        val settlementOutcome = outcome { settlement.get(20, TimeUnit.SECONDS) }

        assertThat(verdictOutcome.exceptionOrNull()).describedAs("the verdict").isNull()
        assertThat(settlementOutcome.exceptionOrNull()).describedAs("the settlement").isNull()

        assertResolved(case, Verdict.GUILTY, timedOut = false)
        assertThat(refunds.existsByCaseId(case)).isTrue()
        assertThat(balances.findByUserIdAndCurrency(victim.id!!, "USD")!!.pendingAmount).isEqualByComparingTo(BigDecimal.ZERO)
    }

    @Test
    fun `the database keeps one event per case and source`() {
        inTransaction { reputation.applyEvent(accused.id!!, -40, "verdict", ReputationSource.TRIBUNAL, caseId = 4242) }

        val second =
            runCatching { inTransaction { reputation.applyEvent(accused.id!!, -40, "verdict", ReputationSource.TRIBUNAL, caseId = 4242) } }

        assertThat(second.exceptionOrNull()).isInstanceOf(DataIntegrityViolationException::class.java)

        // An overturn's correction names its own case; events with no case never collide.
        inTransaction { reputation.applyEvent(accused.id!!, 40, "overturned", ReputationSource.SYSTEM, caseId = 4242) }
        repeat(2) { inTransaction { reputation.applyEvent(accused.id!!, 1, "a clean game", ReputationSource.AUTO) } }

        assertThat(reputationEvents.findAllByUserIdOrderByCreatedAtDesc(accused.id!!)).hasSize(4)
    }

    /** The service as Spring wires it, over the real repositories, money and ratings. */
    private fun service(): TribunalService {
        // The verdict's own ratings, pausable before the victim's credit.
        val verdictRatings =
            object : RatingService(userRatings, history, users) {
                override fun adjust(
                    user: User,
                    variant: GameVariant,
                    speed: Speed,
                    points: Int,
                    reasonGameId: String,
                ): Int {
                    beforeCredit()

                    return super.adjust(user, variant, speed, points, reasonGameId)
                }
            }

        return transactional(
            TribunalService(
                tribunalCaseRepository = cases,
                tribunalVoteRepository = votes,
                moderatorService = mock(TribunalModeratorService::class.java),
                userRepository = users,
                gameRepository = games,
                reputationService = reputation,
                accountLockService = mock(AccountLockService::class.java),
                chatMuteService = mock(ChatMuteService::class.java),
                chatModerationService = mock(ChatModerationService::class.java),
                eventPublisher = ApplicationEventPublisher { if (it is TribunalVerdictEvent) verdicts.add(it) },
                appealPolicy = mock(TribunalAppealPolicy::class.java),
                fairPlayRefundService =
                    FairPlayRefundService(
                        gameRepository = games,
                        moneyService = money,
                        fairPlayRefundRepository = refunds,
                        userRepository = users,
                        ratingService = verdictRatings,
                        ratingHistoryRepository = history,
                        eventPublisher = ApplicationEventPublisher {},
                    ),
                roundAnnulmentService = mock(RoundAnnulmentService::class.java),
                props = TribunalProperties(),
                moderatorFeeService =
                    ModeratorFeeService(
                        moneyService = money,
                        userRepository = users,
                        fairPlayRefundRepository = refunds,
                        props = TribunalModeratorProperties(),
                    ),
            ),
            transactionManager,
        )
    }

    private fun vote(
        case: Long,
        reviewer: String,
        choice: VoteChoice,
    ) = service().castVote(reviewer, case, choice, RATIONALE)

    /** An ENGINE_ASSISTANCE case against [accused], open for an hour more, with [sealed] votes cast by r1… and the rest not. */
    private fun openCase(
        sealed: List<VoteChoice> = listOf(VoteChoice.GUILTY, VoteChoice.GUILTY, VoteChoice.GUILTY, VoteChoice.NOT_GUILTY),
        closesAt: Instant = Instant.now().plus(Duration.ofHours(1)),
        gameId: String? = null,
        roundNumber: Int? = null,
    ): Long {
        val case =
            cases.save(
                TribunalCase(
                    type = TribunalCaseType.ENGINE_ASSISTANCE,
                    gameId = gameId,
                    roundNumber = roundNumber,
                    accusedNickname = accused.nickname,
                    evidence = "eg531",
                    status = CaseStatus.OPEN,
                    openedAt = Date.from(closesAt.minus(Duration.ofHours(72))),
                    closesAt = Date.from(closesAt),
                ),
            )

        (1..5).forEach { n ->
            val choice = sealed.getOrNull(n - 1)

            votes.save(
                TribunalVote(
                    caseId = case.id!!,
                    reviewerNickname = "r$n",
                    vote = choice,
                    rationale = choice?.let { RATIONALE },
                    sealedAt = choice?.let { Date() },
                ),
            )
        }

        return case.id!!
    }

    /** Round 1 of [GAME]: the accused, white, beat the victim for [STAKE], and the victim lost 8 points on it. */
    private fun settledRoundTheAccusedWon() =
        inTransaction {
            val game =
                Game(
                    id = GAME,
                    lobby = board(GAME, white = accused, black = victim),
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.LIMITED,
                    status = GameStatus.RESIGN,
                    winnerSide = GameSide.WHITE,
                    whitePlayerNickname = accused.nickname,
                    blackPlayerNickname = victim.nickname,
                )

            entityManager.persist(game)
            entityManager.persist(
                GameRound(game = game, number = 1, status = GameStatus.RESIGN).also {
                    it.winnerSide = GameSide.WHITE
                    it.whitePlayerId = accused.id
                    it.blackPlayerId = victim.id
                    it.whitePlayerNickname = accused.nickname
                    it.blackPlayerNickname = victim.nickname
                    it.stakeAmount = STAKE
                    it.rakeAmount = BigDecimal("0.10")
                    it.settled = true
                    it.blackRatingDelta = -8
                    it.endedAt = Instant.now()
                },
            )

            val row = userRatings.save(UserRating(user = victim, variant = GameVariant.CLASSIC, speed = Speed.RAPID))

            history.save(
                RatingHistory(
                    user = victim,
                    variant = GameVariant.CLASSIC,
                    speed = Speed.RAPID,
                    rating = row.rating,
                    rd = row.rd,
                    volatility = row.volatility,
                    gameId = GAME,
                ),
            )
        }

    /** A second staked board of the same two players, both stakes held, waiting for its settlement. */
    private fun liveBoardBetweenThem() {
        inTransaction { board(LIVE, white = victim, black = accused) }

        listOf(victim, accused).forEach { inTransaction { money.reserve(it, LIVE, STAKE) } }
    }

    private fun board(
        id: String,
        white: User,
        black: User,
    ): LobbyGame =
        LobbyGame(
            id = id,
            bet = STAKE,
            timeLimit = GameTimeLimit.LIMITED,
            time = 600_000,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.WHITE,
            whitePlayer = white,
            blackPlayer = black,
            creatorNickname = white.nickname,
            creator = white,
            type = GameType.PUBLIC,
        ).also { entityManager.persist(it) }

    private fun player(name: String): User {
        val user = users.save(User(email = "eg531-$name@example.com", nickname = "eg531$name", roles = listOf(UserRole.USER)))

        inTransaction { money.credit(user, BigDecimal("10.00"), BalanceTxType.FIAT_DEPOSIT, null, null) }

        return user
    }

    private fun assertResolved(
        case: Long,
        verdict: Verdict,
        timedOut: Boolean,
    ) {
        val row = JdbcTemplate(dataSource).queryForMap("select status, verdict, timed_out from tribunal_cases where id = ?", case)

        assertThat(listOf(row["status"], row["verdict"], row["timed_out"]))
            .`as`("the case's status, verdict and timed_out")
            .isEqualTo(listOf(CaseStatus.RESOLVED.name, verdict.name, timedOut))
    }

    /** The TRIBUNAL penalties recorded against [case]. */
    private fun penalties(case: Long): Int =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from reputation_events where case_id = ? and source = 'TRIBUNAL'",
            Int::class.java,
            case,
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
        const val GAME = "eg531-game"
        const val LIVE = "eg531-live"
        const val RATIONALE = "The engine lines match move for move across the game."
        val STAKE = BigDecimal("2.00")
        val RAPID = GameCategory(GameVariant.CLASSIC, Speed.RAPID)
    }
}
