package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.dto.LobbyCommissionDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.LobbyGameCanceledEvent
import com.playchess2earn.chess.shared.event.LobbyGameReadyToStartEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.HashOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/**
 * Two requests changing one waiting board at the same moment (EG-507).
 *
 * Every lobby mutator read the row, checked `status == WAIT` in Kotlin, moved
 * money and wrote a full copy back. Nothing held the row between the read and
 * the write, so two requests whose reads both landed before either committed
 * both passed the check. Two accepts both escrowed and both got a 200; the game
 * seated one of them and the lobby the other, and settlement — which reads the
 * lobby's players — paid the one who never played. A cancel crossing an accept
 * refunded the creator under a game that then started; a boost crossing one
 * reserved the creator's money on a board already taken, and wrote the row back
 * to WAIT.
 *
 * Against Postgres because the thing under test is the row lock; a mocked
 * repository has none. The class runs outside the ambient `@DataJpaTest`
 * transaction so each request commits in a transaction of its own, as two HTTP
 * requests do — which also means the rows are real and are removed after each
 * test.
 *
 * The interleaving is pinned rather than left to the scheduler: the first
 * accept is held inside its escrow call until the rival has either reached the
 * money too (the race, as it was) or is parked behind the row (Postgres
 * reports it waiting on a lock). Either way the rival's read is in flight
 * before the first commits.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class LobbyAcceptRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var lobbies: LobbyRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val moneyService = mock(MoneyService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val hashOps = mock(HashOperations::class.java) as HashOperations<String, Any, Any>

    private val published = ConcurrentLinkedQueue<Any>()

    /** Who had money escrowed for the board, in call order. */
    private val reserved = ConcurrentLinkedQueue<String>()

    private val refunds = ConcurrentLinkedQueue<String>()

    private val firstInsideMoney = CountDownLatch(1)
    private val rivalReachedMoney = CountDownLatch(1)

    private val executor = Executors.newFixedThreadPool(2)

    private lateinit var service: LobbyService
    private lateinit var cleo: User
    private lateinit var ann: User
    private lateinit var bob: User
    private val boards = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        cleo = users.save(User(email = "eg507-cleo@example.com", nickname = "eg507cleo", roles = listOf(UserRole.USER)))
        ann = users.save(User(email = "eg507-ann@example.com", nickname = "eg507ann", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "eg507-bob@example.com", nickname = "eg507bob", roles = listOf(UserRole.USER)))

        service =
            LobbyService(
                lobbyRepository = lobbies,
                lobbyMapper =
                    LobbyMapperImpl(UserMapperImpl()).also {
                        ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java))
                    },
                moneyService = moneyService,
                eventPublisher = ApplicationEventPublisher { published.add(it) },
                objectMapper = ObjectMapper(),
                redisTemplate = redisTemplate,
                userService = mock(UserService::class.java),
                userRepository = users,
                accountLockProvider = mock(AccountLockProvider::class.java),
                recordingPolicy = RecordingPolicy(RecordingProperties(), AntiCheatProperties()),
                geoGuard = mock(GeoGuard::class.java),
                responsibleGuard = mock(ResponsibleGuard::class.java),
                limits = LobbyLimitsProperties(),
                antiCheat = AntiCheatProperties(),
                self = mock(LobbyService::class.java),
            )

        // The first accept is ann's; every other escrow is the rival's.
        doAnswer {
            val user = it.arguments[0] as User

            reserved.add(user.nickname)

            if (user.nickname == ann.nickname) {
                firstInsideMoney.countDown()
                holdUntilTheRivalHasRead()
            } else {
                rivalReachedMoney.countDown()
            }

            null
        }.`when`(moneyService).reserve(anyUser(), anyText(), anyAmount())

        doAnswer {
            refunds.add(it.arguments[0] as String)
            rivalReachedMoney.countDown()

            true
        }.`when`(moneyService).cancelReserve(anyText())

        given(moneyService.hasMoneyOnBalance(anyUser(), anyAmount())).willReturn(true)

        // A boost broadcasts over the cached filter hash; an empty one keeps it a no-op.
        given(redisTemplate.opsForHash<Any, Any>()).willReturn(hashOps)
        given(hashOps.entries(anyText())).willReturn(mutableMapOf())
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()
        lobbies.deleteAllById(boards)
        users.deleteAll(listOf(cleo, ann, bob))
    }

    @Test
    @GameRule("GR-PRES-12")
    fun `of two players accepting one board at once, one sits down and the other is refused before any money moves`() {
        val board = waitingBoard()

        val (first, second) = race(first = { service.acceptGame(ann, board) }, rival = { service.acceptGame(bob, board) })

        assertThat(first.exceptionOrNull()).isNull()
        assertRefused(second, "Lobby game is accepted")

        // One escrow from the acceptors, and it is the seated player's.
        assertThat(reserved).containsExactly(ann.nickname)

        val row = lobbies.findById(board).get()

        assertThat(row.status).isEqualTo(LobbyGameStatus.ACCEPTED)
        assertThat(row.acceptedNickname).isEqualTo(ann.nickname)
        assertThat(row.blackPlayer?.nickname).isEqualTo(ann.nickname)

        // One game to create, not two listeners racing to insert it.
        assertThat(published.filterIsInstance<LobbyGameReadyToStartEvent>()).hasSize(1)
    }

    @Test
    fun `a cancel that arrives while the board is being accepted is refused, and the creator's stake stays in escrow`() {
        val board = waitingBoard()

        val (first, second) = race(first = { service.acceptGame(ann, board) }, rival = { service.cancelGame(cleo, board) })

        assertThat(first.exceptionOrNull()).isNull()
        assertRefused(second, "Lobby is accepted")

        // A refund here would leave the game that just started with one stake.
        assertThat(refunds).isEmpty()
        assertThat(lobbies.findById(board).get().status).isEqualTo(LobbyGameStatus.ACCEPTED)
        assertThat(published.filterIsInstance<LobbyGameCanceledEvent>()).isEmpty()
    }

    @Test
    fun `a boost that arrives while the board is being accepted is refused, and reserves nothing`() {
        val board = waitingBoard()

        val (first, second) =
            race(
                first = { service.acceptGame(ann, board) },
                rival = { service.setGameCommission(cleo, LobbyCommissionDto(id = board, commission = BigDecimal.ONE)) },
            )

        assertThat(first.exceptionOrNull()).isNull()
        assertRefused(second, "Lobby game not found in the waiting list")

        assertThat(reserved).containsExactly(ann.nickname)

        // The boost wrote its copy of the row last, from what it had read: the
        // board went back to WAIT with nobody seated, under a game in play.
        val row = lobbies.findById(board).get()

        assertThat(row.status).isEqualTo(LobbyGameStatus.ACCEPTED)
        assertThat(row.acceptedNickname).isEqualTo(ann.nickname)
        assertThat(row.commission).isEqualByComparingTo(BigDecimal.ZERO)
    }

    @Test
    fun `cancelling every challenge skips the one being accepted at that moment`() {
        val board = waitingBoard(challenged = ann)

        val (first, second) = race(first = { service.acceptGame(ann, board) }, rival = { service.cancelAllChallenges(cleo) })

        assertThat(first.exceptionOrNull()).isNull()
        // Not an error: there was nothing left to cancel by the time it could look.
        assertThat(second.exceptionOrNull()).isNull()

        assertThat(refunds).isEmpty()
        assertThat(lobbies.findById(board).get().status).isEqualTo(LobbyGameStatus.ACCEPTED)
        assertThat(published.filterIsInstance<LobbyGameCanceledEvent>()).isEmpty()
    }

    /**
     * `NotificationService.accept` reads the invite first, and the invite
     * brings the lobby with it (`Notification.lobbyGame` is EAGER), so the
     * accept runs in a transaction that already holds the board — as it was
     * when the notification was read. A read that hands back that instance sees
     * WAIT however long it waited for the row.
     */
    @Test
    fun `an accept made after its transaction has already read the board still sees the cancel committed since`() {
        val board = waitingBoard(challenged = ann)

        val accepted =
            runCatching {
                inTransaction {
                    lobbies.findById(board)

                    inTransaction(TransactionDefinition.PROPAGATION_REQUIRES_NEW) { service.cancelGame(cleo, board) }

                    service.acceptGame(ann, board)
                }
            }

        assertRefused(accepted, "Lobby game is accepted")

        assertThat(reserved).isEmpty()
        assertThat(refunds).containsExactly(board)
        assertThat(lobbies.findById(board).get().status).isEqualTo(LobbyGameStatus.CANCELED)
        assertThat(published.filterIsInstance<LobbyGameReadyToStartEvent>()).isEmpty()
    }

    /** A staked board [cleo] posted, waiting with her seated as white. */
    private fun waitingBoard(challenged: User? = null): String =
        lobbies
            .saveAndFlush(
                LobbyGame(
                    bet = BigDecimal("2.00"),
                    timeLimit = GameTimeLimit.LIMITED,
                    time = 180_000,
                    variant = GameVariant.CLASSIC,
                    recordable = true,
                    side = GameSideSelection.WHITE,
                    whitePlayer = cleo,
                    creatorNickname = cleo.nickname,
                    creator = cleo,
                    type = if (challenged == null) GameType.PUBLIC else GameType.CHALLENGE,
                    nicknameToChallenge = challenged?.nickname,
                ),
            ).id
            .also { boards.add(it) }

    /**
     * Runs [first] and, once it is inside its escrow call, [rival] — each in a
     * transaction of its own on its own thread, as two requests would be.
     */
    private fun race(
        first: () -> Any?,
        rival: () -> Any?,
    ): Pair<Result<Any?>, Result<Any?>> {
        val firstDone = executor.submit<Any?> { inTransaction { first() } }

        assertThat(firstInsideMoney.await(10, TimeUnit.SECONDS)).describedAs("the first accept reached its escrow").isTrue()

        val rivalDone = executor.submit<Any?> { inTransaction { rival() } }

        return outcome { firstDone.get(10, TimeUnit.SECONDS) } to outcome { rivalDone.get(10, TimeUnit.SECONDS) }
    }

    /**
     * Keeps the first transaction open, row and all, until the rival's read is
     * in flight: it reached the money as well, or Postgres has it waiting on a
     * lock. Bounded, so a rival that does neither cannot hang the suite.
     */
    private fun holdUntilTheRivalHasRead() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        while (System.nanoTime() < deadline) {
            if (rivalReachedMoney.count == 0L || someoneWaitsOnALock()) return

            Thread.sleep(10)
        }
    }

    private fun someoneWaitsOnALock(): Boolean =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
            Int::class.java,
        )!! > 0

    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(
        propagation: Int = TransactionDefinition.PROPAGATION_REQUIRED,
        block: () -> T,
    ): T =
        TransactionTemplate(transactionManager)
            .apply { propagationBehavior = propagation }
            .execute { block() } as T

    private fun outcome(block: () -> Any?): Result<Any?> =
        try {
            Result.success(block())
        } catch (e: ExecutionException) {
            Result.failure(e.cause!!)
        }

    private fun assertRefused(
        outcome: Result<Any?>,
        message: String,
    ) {
        assertThat(outcome.exceptionOrNull())
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining(message)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)
    }

    private fun anyUser(): User = nn(any(User::class.java))

    private fun anyAmount(): BigDecimal = nn(any(BigDecimal::class.java))

    private fun anyText(): String = nn(anyString())

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
