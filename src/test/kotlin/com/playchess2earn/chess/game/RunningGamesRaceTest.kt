package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.AfterCommitListener
import com.playchess2earn.chess.shared.web.StompPushes
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.reset
import org.redisson.api.RedissonClient
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.cache.CacheManager
import org.springframework.cache.annotation.EnableCaching
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/**
 * The running-games list against the database it describes (EG-517).
 *
 * A game's transaction told [RunningGamesService] what changed, and the
 * service rewrote each player's cached list under a Redisson lock. The cache
 * is transaction-aware: the write, and the fill of a list read on a miss,
 * landed at the commit, after the lock was gone. Two changes for one player
 * on two replicas -- a game ending on one, a move or a new game on the other
 * -- each read the same list, and whichever committed last decided it: an
 * ended game stayed listed, or a new one never was. Nothing expired it, so
 * it stayed so until that player's next change. And the lock was taken
 * inside the game's transaction, with its rows locked: a replica that died
 * holding it held every change of that player's games for 30 s.
 *
 * Everything that matters is real here: Postgres, the application's
 * transaction-aware cache manager on Redis, a Redisson client, the listener
 * that sends a user's frames once the change has committed. Only the broker
 * is not: [StompPushes] records what it was handed, in order. Each change is
 * a transaction of its own, made and announced as GameService makes and
 * announces it, and the commits are put in the order that lost the list.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(RunningGamesService::class, AfterCommitListener::class, RunningGamesRaceTest.Beans::class)
class RunningGamesRaceTest : PostgresRepositoryTest() {
    @TestConfiguration
    @EnableCaching
    class Beans {
        /** The application's: transaction-aware, on Redis. */
        @Bean
        fun cacheManager(): CacheManager = RedisTest.cacheManager

        /** The application has one; a lock held through it by a dead replica must hold nothing up. */
        @Bean
        fun redissonClient(): RedissonClient = RedisTest.redisson

        @Bean
        fun gameMapper(): GameMapper =
            GameMapperImpl(
                LobbyMapperImpl(UserMapperImpl()).also {
                    ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java))
                },
                GameMoveMapperImpl(),
            ).also {
                ReflectionTestUtils.setField(it, "frameSettings", GameFrameSettings(MoneyProperties(), GameDisconnectProperties()))
            }

        @Bean
        fun pushes(): StompPushes = mock(StompPushes::class.java)

        @Bean
        fun emailService(): EmailService = mock(EmailService::class.java)

        @Bean
        fun liveKitService(): LiveKitService = mock(LiveKitService::class.java)

        @Bean
        fun recordingService(): RecordingService = mock(RecordingService::class.java)
    }

    @Autowired private lateinit var service: RunningGamesService

    @Autowired private lateinit var pushes: StompPushes

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    /** Every frame handed to the broker, in the order it was handed over. */
    private val pushed = ConcurrentLinkedQueue<Pair<String, Any>>()

    private lateinit var ann: User
    private lateinit var bob: User
    private lateinit var cid: User

    @BeforeEach
    fun setUp() {
        reset(pushes)
        doAnswer {
            pushed.add(it.getArgument<String>(0) to it.getArgument<Any>(1))
            null
        }.`when`(pushes).publish(anyString(), nn(any()))

        ann = users.save(User(email = "eg517-ann@example.com", nickname = "eg517ann", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "eg517-bob@example.com", nickname = "eg517bob", roles = listOf(UserRole.USER)))
        cid = users.save(User(email = "eg517-cid@example.com", nickname = "eg517cid", roles = listOf(UserRole.USER)))

        // Ann plays bob on A and cid on B; B's game is made by the test
        // that needs it.
        inTransaction {
            entityManager.persist(game(lobby(A, white = ann, black = bob)))
            lobby(B, white = ann, black = cid)
        }
    }

    @AfterEach
    fun tearDown() {
        RedisTest.redisTemplate.delete(lockOf(ann))

        // A transaction parked on the lock gets it once the lock's time is up.
        executor.shutdown()
        executor.awaitTermination(45, TimeUnit.SECONDS)

        val jdbc = JdbcTemplate(dataSource)

        jdbc.update("delete from moves where game_id in (?, ?)", A, B)
        jdbc.update("delete from games where id in (?, ?)", A, B)
        jdbc.update("delete from lobby where id in (?, ?)", A, B)
        users.deleteAll(listOf(ann, bob, cid))

        RedisTest.redisTemplate.delete(listOf(ann, bob, cid).map { "running_games_cache::${it.id}" })
    }

    @Test
    fun `a game ended while a move was made in another of the player's games is listed no more`() {
        inTransaction { entityManager.persist(game(entityManager.find(LobbyGame::class.java, B))) }
        subscribe()

        // The move in B has done its work when A ends, and commits last.
        race(
            first = { moveIn(B) },
            second = { end(A) },
        )

        assertThat(listed(ann)).isEqualTo(listOf(B to 3))
        assertThat(lastPushTo(ann)).isEqualTo(listOf(B to 3))
        assertThat(listed(bob)).isEmpty()
        assertThat(lastPushTo(bob)).isEqualTo(emptyList<Pair<String, Int?>>())
        assertThat(listed(cid)).isEqualTo(listOf(B to 3))
        assertThat(lastPushTo(cid)).isEqualTo(listOf(B to 3))
    }

    @Test
    fun `a game started while another of the player's games ended is listed`() {
        subscribe()

        // A's ending has done its work when B starts, and commits last.
        race(
            first = { end(A) },
            second = { start(B) },
        )

        assertThat(listed(ann)).isEqualTo(listOf(B to 0))
        assertThat(lastPushTo(ann)).isEqualTo(listOf(B to 0))
        assertThat(listed(bob)).isEmpty()
        assertThat(lastPushTo(bob)).isEqualTo(emptyList<Pair<String, Int?>>())
        assertThat(listed(cid)).isEqualTo(listOf(B to 0))
        assertThat(lastPushTo(cid)).isEqualTo(listOf(B to 0))
    }

    @Test
    fun `a lock a dead replica left on a player's list holds up none of their games`() {
        subscribe()

        // As Redisson leaves it: a hash naming its holder, for the 30 s of
        // its watchdog lease.
        RedisTest.redisTemplate.execute { connection ->
            val key = lockOf(ann).toByteArray()

            connection.hashCommands().hSet(key, "dead-replica:1".toByteArray(), "1".toByteArray())
            connection.keyCommands().pExpire(key, 30_000)
        }

        val started = System.nanoTime()
        val ending = executor.submit { inTransaction { end(A) } }
        val ended = runCatching { ending.get(5, TimeUnit.SECONDS) }.isSuccess
        val tookMs = (System.nanoTime() - started) / 1_000_000

        assertThat(ended).describedAs("the game's ending committed within 5 s").isTrue()
        assertThat(tookMs).describedAs("the game's ending, in ms").isLessThan(1_000)
        assertThat(listed(ann)).isEmpty()
        assertThat(lastPushTo(ann)).isEqualTo(emptyList<Pair<String, Int?>>())
    }

    @Test
    fun `a game's change that rolls back pushes nothing and leaves the lists as they were`() {
        subscribe()

        assertThatThrownBy {
            inTransaction {
                end(A)

                throw IllegalStateException("rolled back")
            }
        }.hasMessage("rolled back")

        assertThat(pushed).isEmpty()
        assertThat(listed(ann)).isEqualTo(listOf(A to 2))
        assertThat(listed(bob)).isEqualTo(listOf(A to 2))
    }

    @Test
    fun `a finished game whose rematch is on offer stays listed until the offer is answered`() {
        // As the pushes always had it: the board the rematch would be played
        // on, there to go back to.
        subscribe()

        inTransaction { change(A) { it.copy(status = GameStatus.OFFER_REMATCH, offerNickname = bob.nickname, currentSide = null) } }

        assertThat(listed(ann)).isEqualTo(listOf(A to 2))
        assertThat(lastPushTo(ann)).isEqualTo(listOf(A to 2))
        assertThat(listed(bob)).isEqualTo(listOf(A to 2))

        inTransaction { change(A) { it.copy(status = GameStatus.RESIGN, offerNickname = null) } }

        assertThat(listed(ann)).isEmpty()
        assertThat(lastPushTo(ann)).isEqualTo(emptyList<Pair<String, Int?>>())
        assertThat(listed(bob)).isEmpty()
    }

    /** Each player opens a page: the snapshot their subscription gets. */
    private fun subscribe() {
        listOf(ann, bob, cid).forEach { service.getRunningGames(it.id!!) }
    }

    /** The list a subscription gets now, as (game, half-moves). */
    private fun listed(user: User): List<Pair<String, Int?>> = service.getRunningGames(user.id!!).map { it.id to it.halfMoves }

    /** The list last pushed to [user]'s running-games topic, as (game, half-moves); null if none was. */
    private fun lastPushTo(user: User): List<Pair<String, Int?>>? =
        pushed
            .filter { (destination, _) -> destination == "/topic/user/${user.id}/running" }
            .lastOrNull()
            ?.let { (_, payload) ->
                @Suppress("UNCHECKED_CAST")
                (payload as List<StompGameDto>).map { it.id to it.halfMoves }
            }

    /** The game on [id] lost on time by white, saved and announced as the sweep does. */
    private fun end(id: String) {
        val game = games.findById(id).get()
        val ended =
            games.save(
                game.copy(
                    status = GameStatus.TIMEOUT,
                    conclusionReason = GameConclusionReason.TIMEOUT,
                    currentSide = null,
                    winnerSide = GameSide.BLACK,
                ),
            )

        service.updateCachesAndSend(ended)
    }

    /** The game on [id] as [edit] leaves it, saved and announced as a command's change is. */
    private fun change(
        id: String,
        edit: (Game) -> Game,
    ) {
        val changed = games.save(edit(games.findById(id).get()))

        service.updateCachesAndSend(changed)
    }

    /** One more half-move on [id], saved and announced as a move is. */
    private fun moveIn(id: String) {
        val game = games.findById(id).get()
        val moved = games.save(game.copy(halfMoves = game.halfMoves + 1, currentSide = game.currentSide!!.negate()))

        service.updateCachesAndSend(moved)
    }

    /** The game of lobby [id], created and announced as an accepted lobby's is. */
    private fun start(id: String) {
        val started = game(entityManager.find(LobbyGame::class.java, id), status = GameStatus.START, halfMoves = 0)

        entityManager.persist(started)
        service.updateCachesAndSend(started)
    }

    /**
     * Runs [first] in a transaction of its own and, once it has done its work
     * but not committed, [second] in another, to its end. Then the first
     * commits: the order in which two changes lost the list.
     */
    private fun race(
        first: () -> Unit,
        second: () -> Unit,
    ) {
        val firstWorked = CountDownLatch(1)
        val secondDone = CountDownLatch(1)

        val firstOutcome =
            executor.submit {
                inTransaction {
                    first()
                    firstWorked.countDown()
                    secondDone.await(10, TimeUnit.SECONDS)
                }
            }

        assertThat(firstWorked.await(10, TimeUnit.SECONDS)).describedAs("the first change did its work").isTrue()

        val secondOutcome =
            executor.submit {
                try {
                    inTransaction { second() }
                } finally {
                    secondDone.countDown()
                }
            }

        secondOutcome.get(20, TimeUnit.SECONDS)
        firstOutcome.get(20, TimeUnit.SECONDS)
    }

    private fun lobby(
        id: String,
        white: User,
        black: User,
    ): LobbyGame =
        LobbyGame(
            id = id,
            bet = BigDecimal.ZERO,
            timeLimit = GameTimeLimit.UNLIMITED,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.WHITE,
            whitePlayer = white,
            blackPlayer = black,
            creatorNickname = white.nickname,
            creator = white,
            type = GameType.PUBLIC,
        ).also { entityManager.persist(it) }

    /** A correspondence board of [lobby]'s, white to move after 1.e4 e5 unless said otherwise. */
    private fun game(
        lobby: LobbyGame,
        status: GameStatus = GameStatus.PROGRESS,
        halfMoves: Int = 2,
    ): Game =
        Game(
            id = lobby.id,
            lobby = lobby,
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.UNLIMITED,
            status = status,
            currentSide = GameSide.WHITE,
            whitePlayerNickname = lobby.whitePlayer!!.nickname,
            blackPlayerNickname = lobby.blackPlayer!!.nickname,
            halfMoves = halfMoves,
        )

    private fun lockOf(user: User): String = "running_games_lock:${user.id}"

    private fun inTransaction(block: () -> Unit) {
        TransactionTemplate(transactionManager).executeWithoutResult { block() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val A = "eg517-a"
        const val B = "eg517-b"
    }
}
