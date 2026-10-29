package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.lobby.dto.LobbyGameDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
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
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

/**
 * Two Full creates by one player at the same moment (GR-PRES-18, EG-639).
 *
 * Whether a player already holds a Full seat is a read: a Full board of their
 * own still waiting, a Full search, a Full game. Two creates whose reads both
 * land before either commits both pass it, and the player sits at two Full
 * tables on one screen grant — the two rooms one "Stop sharing" would lapse
 * together. The player's own claim queues the second create behind the first,
 * and the answer it is given under the claim is the one that counts.
 *
 * Against Postgres because the thing under test is the advisory lock; a
 * mocked repository has none. The class runs outside the ambient
 * `@DataJpaTest` transaction, as `LobbyAcceptRaceTest` does, so each create
 * commits in a transaction of its own, as two HTTP requests do.
 *
 * The interleaving is pinned rather than left to the scheduler: the first
 * create is held inside its escrow call, its board written but not committed,
 * until Postgres reports the rival waiting on an advisory lock — its unlocked
 * answer already given, and wrong, since the first board was not yet visible
 * to it.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class LobbyFullTableRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var lobbies: LobbyRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val moneyService = mock(MoneyService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val hashOps = mock(HashOperations::class.java) as HashOperations<String, Any, Any>

    /** The boards money was escrowed for, in call order. */
    private val reserved = ConcurrentLinkedQueue<String>()

    private val escrows = AtomicInteger()
    private val firstInsideMoney = CountDownLatch(1)
    private val rivalWaitedOnTheClaim = AtomicBoolean()

    private val executor = Executors.newFixedThreadPool(2)

    private lateinit var service: LobbyService
    private lateinit var cleo: User

    @BeforeEach
    fun setUp() {
        cleo = users.save(User(email = "eg639-cleo@example.com", nickname = "eg639cleo", roles = listOf(UserRole.USER)))

        service =
            LobbyService(
                lobbyRepository = lobbies,
                lobbyMapper = LobbyMapperImpl(UserMapperImpl()),
                moneyService = moneyService,
                eventPublisher = ApplicationEventPublisher { },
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
                seatCapture = mock(SeatCaptureService::class.java),
                fullSeats =
                    FullSeatGuard(
                        lobbyRepository = lobbies,
                        store = MatchmakingStore(FakeRedis().template),
                        liveSeats = LiveRecordableSeatPort { false },
                    ),
                self = mock(LobbyService::class.java),
            )

        // The first escrow is held; a second one is a create that got past the rule.
        doAnswer {
            reserved.add(it.arguments[1] as String)

            if (escrows.incrementAndGet() == 1) {
                firstInsideMoney.countDown()
                holdUntilTheRivalWaitsOnTheClaim()
            }

            null
        }.`when`(moneyService).reserve(anyUser(), anyText(), anyAmount())

        // A public board is broadcast over the cached filter hash; an empty one keeps it a no-op.
        given(redisTemplate.opsForHash<Any, Any>()).willReturn(hashOps)
        given(hashOps.entries(anyText())).willReturn(mutableMapOf())
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()
        lobbies.deleteAll(lobbies.findByCreatorNicknameAndTypeAndStatus(cleo.nickname, GameType.PUBLIC, LobbyGameStatus.WAIT))
        users.delete(cleo)
    }

    @Test
    @GameRule("GR-PRES-18")
    fun `of two Full creates by one player at the same moment, one posts and the other is refused before any money moves`() {
        val first = executor.submit<Any?> { inTransaction { service.createGame(cleo, fullTable()) } }

        assertThat(firstInsideMoney.await(10, TimeUnit.SECONDS)).describedAs("the first create reached its escrow").isTrue()

        val rival = executor.submit<Any?> { inTransaction { service.createGame(cleo, fullTable()) } }

        val posted = outcome { first.get(10, TimeUnit.SECONDS) }.getOrThrow() as LobbyGameDto
        val refused = outcome { rival.get(10, TimeUnit.SECONDS) }.exceptionOrNull()

        assertThat(rivalWaitedOnTheClaim.get()).describedAs("the rival queued on the creator's claim").isTrue()

        assertThat(refused).isInstanceOf(CodedApiException::class.java)
        assertThat((refused as CodedApiException).code).isEqualTo(ApiErrorCode.FULL_TABLE_HELD)
        assertThat(refused.statusCode).isEqualTo(HttpStatus.CONFLICT)

        // One escrow, and it is the posted board's.
        assertThat(reserved).containsExactly(posted.id)

        val waiting = lobbies.findByCreatorNicknameAndTypeAndStatus(cleo.nickname, GameType.PUBLIC, LobbyGameStatus.WAIT)

        assertThat(waiting.map { it.id }).containsExactly(posted.id)
    }

    /** A staked Full board [cleo] posts, as the create form sends it. */
    private fun fullTable() =
        LobbyGameCreateDto(
            bet = BigDecimal("2.00"),
            time = 180_000,
            timeIncrement = 0,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = true,
            side = GameSideSelection.WHITE,
            type = GameType.PUBLIC,
            screenCapable = true,
        )

    /**
     * Keeps the first transaction open, its board uncommitted, until the
     * rival is parked on the claim — or has got past it to the money, which
     * is the failure this test exists for. Bounded, so a rival that does
     * neither cannot hang the suite.
     */
    private fun holdUntilTheRivalWaitsOnTheClaim() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        while (System.nanoTime() < deadline) {
            if (advisoryLockWaiters() == 1) {
                rivalWaitedOnTheClaim.set(true)
                return
            }

            if (escrows.get() > 1) return

            Thread.sleep(10)
        }
    }

    private fun advisoryLockWaiters(): Int =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from pg_locks where locktype = 'advisory' and not granted",
            Int::class.java,
        )!!

    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private fun outcome(block: () -> Any?): Result<Any?> =
        try {
            Result.success(block())
        } catch (e: ExecutionException) {
            Result.failure(e.cause!!)
        }

    private fun anyUser(): User = nn(any(User::class.java))

    private fun anyAmount(): BigDecimal = nn(any(BigDecimal::class.java))

    private fun anyText(): String = nn(anyString())

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
