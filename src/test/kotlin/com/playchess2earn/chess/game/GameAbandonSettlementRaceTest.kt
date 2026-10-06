package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.reputation.ReputationAdapter
import com.playchess2earn.chess.reputation.ReputationEventRepository
import com.playchess2earn.chess.reputation.ReputationService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameCategory
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource
import kotlin.math.roundToInt

/**
 * A stale game abandoned while another game of one of its players is settled
 * (EG-508, owner decision 2 of 2026-10-06).
 *
 * A rating settlement locks both players' users rows and then moves their
 * money: `GameService.settleRating` calls `RatingService.settle`, then
 * `MoneyService.settle`. The stale abandon moved the money first — both stakes
 * back — and wrote the abandoner's users row last, with the reputation hit.
 * Crossing a settlement of that player, each held what the other wanted next,
 * and Postgres broke the deadlock by failing one of them. Money rows are only
 * written with MONEY_ENFORCE on, so only there.
 *
 * The abandon is GameService's own against Postgres, with what lies outside
 * the database mocked (caches, Redis, the save of the games row through
 * `self`). The settlement is settleRating's two calls in settleRating's order.
 * Pinned as the other race tests are: the abandon does its work and holds its
 * transaction open until the settlement is done or parked on a lock.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GameAbandonSettlementRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var userRatings: UserRatingRepository

    @Autowired private lateinit var history: RatingHistoryRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var lobbies: LobbyRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var reputationEvents: ReputationEventRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    private val cacheManager = mock(CacheManager::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val self = mock(GameService::class.java)

    private lateinit var money: MoneyService
    private lateinit var rating: RatingService
    private lateinit var service: GameService
    private lateinit var ann: User
    private lateinit var bob: User
    private lateinit var cid: User

    @BeforeEach
    fun setUp() {
        money = MoneyService(balances, ledger, MoneyProperties(enforce = true))
        rating = RatingService(userRatings, history, users)

        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        @Suppress("UNCHECKED_CAST")
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service =
            GameService(
                cacheManager = cacheManager,
                entityManager = entityManager,
                gameMapper = mock(GameMapper::class.java),
                gameMoveMapper = mock(GameMoveMapper::class.java),
                gameRepository = games,
                gamePresenceService = mock(GamePresenceService::class.java),
                gameRoundRepository = mock(GameRoundRepository::class.java),
                lichessMapper = mock(LichessMapper::class.java),
                eventPublisher = mock(ApplicationEventPublisher::class.java),
                lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
                moneyService = money,
                maintenanceState = mock(MaintenanceStatePort::class.java),
                ratingService = rating,
                redisTemplate = redisTemplate,
                runningGamesService = mock(RunningGamesService::class.java),
                userService = mock(com.playchess2earn.chess.user.UserService::class.java),
                lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
                self = self,
                lobbyRepository = lobbies,
                reputationPort = ReputationAdapter(ReputationService(users, reputationEvents), users),
                referralPort = mock(ReferralPort::class.java),
                trophyPort = mock(TrophyPort::class.java),
                tournamentPort = mock(TournamentPort::class.java),
                gameLimits = GameLimitsProperties(),
                antiCheat = AntiCheatProperties(),
            )

        ann = player("ann")
        bob = player("bob")
        cid = player("cid")

        inTransaction {
            // A board gone stale with white to move: ann is the one who left.
            val stale = board(STALE, white = ann, black = bob)

            entityManager.persist(
                Game(
                    id = STALE,
                    lobby = stale,
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.LIMITED,
                    status = GameStatus.PROGRESS,
                    whitePlayerNickname = ann.nickname,
                    blackPlayerNickname = bob.nickname,
                    halfMoves = 4,
                ),
            )
            board(LIVE, white = ann, black = cid)
        }

        listOf(ann to STALE, bob to STALE, ann to LIVE, cid to LIVE).forEach { (player, board) ->
            inTransaction { money.reserve(player, board, STAKE) }
        }
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        jdbc.update("delete from games where id in (?, ?)", STALE, LIVE)
        jdbc.update("delete from lobby where id in (?, ?)", STALE, LIVE)

        listOf(ann, bob, cid).forEach {
            listOf("balance_transactions", "user_balances", "reputation_events", "rating_history", "user_ratings").forEach { table ->
                jdbc.update("delete from $table where user_id = ?", it.id)
            }
        }

        users.deleteAll(listOf(ann, bob, cid))
    }

    @Test
    fun `a stale game of a player is abandoned while another game of theirs is settled, and both go through`() {
        val race =
            race(
                first = { service.abandonStaleGame(STALE) },
                rival = {
                    val live = lobbies.findById(LIVE).get()

                    rating.settle(live.whitePlayer!!, live.blackPlayer!!, RAPID, scoreWhite = 1.0, gameId = LIVE)
                    money.settle(LIVE, STAKE, ann.id!!, cid.id!!, winnerUserId = ann.id)
                },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()
        assertThat(race.first.getOrNull()).isEqualTo(AbandonOutcome.ABANDONED)

        // Both stakes back from the stale board, the live one paid out: nothing
        // of ann's is held any more.
        assertThat(balances.findByUserIdAndCurrency(ann.id!!, "USD")!!.pendingAmount).isEqualByComparingTo(BigDecimal.ZERO)

        val row = users.findById(ann.id!!).get()
        val rapid = userRatings.findByUserIdAndVariantAndSpeed(ann.id!!, GameVariant.CLASSIC, Speed.RAPID)!!

        assertThat(row.reputation).isEqualTo(77)
        assertThat(rapid.gamesCount).isEqualTo(1)
        assertThat(row.rating).isEqualTo(rapid.rating.roundToInt())
    }

    private fun player(name: String): User {
        val user = users.save(User(email = "eg508-$name@example.com", nickname = "eg508$name", roles = listOf(UserRole.USER)))

        inTransaction { money.credit(user, BigDecimal("10.00"), BalanceTxType.FIAT_DEPOSIT, null, null) }

        return user
    }

    /** A staked rapid board with both seats taken. */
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

    private class Race(
        val first: Result<Any?>,
        val rival: Result<Any?>,
    )

    /**
     * Runs [first] in a transaction of its own and, once it has done its work
     * but not committed, [rival] in another. The first commits once the rival
     * is done or parked on a lock — bounded, so a rival that does neither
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

        assertThat(firstWorked.await(10, TimeUnit.SECONDS)).describedAs("the abandon did its work").isTrue()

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
        const val STALE = "eg508-stale"
        const val LIVE = "eg508-live"
        val STAKE = BigDecimal("2.00")
        val RAPID = GameCategory(GameVariant.CLASSIC, Speed.RAPID)
    }
}
