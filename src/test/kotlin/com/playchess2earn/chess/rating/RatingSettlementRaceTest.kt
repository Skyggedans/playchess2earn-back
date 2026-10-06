package com.playchess2earn.chess.rating

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.shared.chess.GameCategory
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.test.util.ReflectionTestUtils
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
 * Two rating settlements of one player at the same moment (EG-508).
 *
 * `settleAt` read the player's `user_ratings` row without a lock, ran Glicko-2
 * in Kotlin and wrote the whole row back. Two settlements whose reads both
 * landed before either committed both started from the same row, and the
 * second write erased the first: on the EG-503 stand a player who resigned two
 * games at once five times ended with `games_count` 12 against 17 history
 * rows. For a player's first game in a category both inserted the row, and the
 * second died on the unique key instead of being refused as stale.
 *
 * Against Postgres because the thing under test is what the database lets two
 * transactions do; mocked repositories have no rows and no locks. The class
 * runs outside the ambient `@DataJpaTest` transaction so each settlement
 * commits in a transaction of its own, as two game endings do — which also
 * means the rows are real and are removed after each test.
 *
 * The interleaving is pinned rather than left to the scheduler: the first
 * settlement does all its work and then holds its transaction open until the
 * rival is either finished or parked on a lock. Parked on a lock is where the
 * rival of a lost update ends up too — after its stale read, at its write — so
 * the tests check what was written, not whether anybody waited.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RatingSettlementRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var userRatings: UserRatingRepository

    @Autowired private lateinit var history: RatingHistoryRepository

    @Autowired private lateinit var lobbies: LobbyRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    private lateinit var service: RatingService
    private val players = mutableListOf<User>()
    private val boards = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        service = RatingService(userRatings, history, users)
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()
        lobbies.deleteAllById(boards)

        val jdbc = JdbcTemplate(dataSource)

        players.forEach {
            jdbc.update("delete from rating_history where user_id = ?", it.id)
            jdbc.update("delete from user_ratings where user_id = ?", it.id)
        }

        users.deleteAll(players)
    }

    @Test
    @GameRule("GR-SCORE-12")
    fun `two rated games of one player that end at once both count, the second from the rating the first left`() {
        val ann = player("ann")
        val bob = player("bob")
        val cid = player("cid")

        standing(ann, Speed.RAPID, rating = 1500.0, gamesCount = 3)

        val race = race(first = { win(ann, bob, "eg508-a") }, rival = { win(ann, cid, "eg508-b") })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val afterFirst = Glicko2.update(Glicko2Rating(rating = 1500.0), NEWCOMER, 1.0)
        val afterSecond = Glicko2.update(afterFirst, NEWCOMER, 1.0)
        val points = historyOf(ann, Speed.RAPID)

        assertThat(points.map { it.gameId }).containsExactly("eg508-a", "eg508-b")
        assertThat(points[0].rating).isCloseTo(afterFirst.rating, within(1e-9))
        assertThat(points[1].rating).isCloseTo(afterSecond.rating, within(1e-9))

        val row = rowOf(ann, Speed.RAPID)

        assertThat(row.gamesCount).isEqualTo(5)
        assertThat(row.rating).isEqualTo(points.last().rating)
        assertThat(headlineOf(ann)).isEqualTo(afterSecond.rating.roundToInt())
    }

    @Test
    fun `two first games in a category that end at once both count, and neither fails on the unique key`() {
        val ann = player("ann")
        val bob = player("bob")
        val cid = player("cid")

        val race = race(first = { win(ann, bob, "eg508-a") }, rival = { win(ann, cid, "eg508-b") })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val points = historyOf(ann, Speed.RAPID)
        val row = rowOf(ann, Speed.RAPID)

        assertThat(points.map { it.gameId }).containsExactly("eg508-a", "eg508-b")
        assertThat(row.gamesCount).isEqualTo(2)
        assertThat(row.rating).isEqualTo(points.last().rating)
    }

    /**
     * One game ended twice at once — a draw accepted while the other side
     * resigns, the sweep's flag against a late move. Both players are new to
     * the category, so both endings insert their rows. Here the second ending
     * has to wait and then go through; what refuses it is the games row's
     * version when GameService saves the game (GAME_STATE_STALE), and that
     * check needs it to get that far rather than die on `uq_user_ratings`.
     */
    @Test
    fun `a game ended twice at once by players new to the category waits instead of failing on the unique key`() {
        val ann = player("ann")
        val bob = player("bob")

        val race = race(first = { win(ann, bob, "eg508-a") }, rival = { win(ann, bob, "eg508-a") })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()
    }

    @Test
    fun `a player white in one game and black in another, both ending at once, keeps both results`() {
        val ann = player("ann")
        val bob = player("bob")

        standing(ann, Speed.RAPID, rating = 1500.0, gamesCount = 3)
        standing(bob, Speed.RAPID, rating = 1500.0, gamesCount = 3)

        val race =
            race(
                first = { service.settle(ann, bob, RAPID, scoreWhite = 1.0, gameId = "eg508-a") },
                rival = { service.settle(bob, ann, RAPID, scoreWhite = 1.0, gameId = "eg508-b") },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        listOf(ann, bob).forEach {
            val row = rowOf(it, Speed.RAPID)

            assertThat(row.gamesCount).describedAs(it.nickname).isEqualTo(5)
            assertThat(row.rating).describedAs(it.nickname).isEqualTo(historyOf(it, Speed.RAPID).last().rating)
        }
    }

    /**
     * Lowest id first is what keeps any other locker that goes in id order —
     * a transaction taking two players one after the other — from crossing a
     * settlement. Without the ORDER BY a settlement takes the rows in whatever
     * order the table holds them, and a row's latest version sits wherever its
     * last write put it.
     */
    @Test
    fun `a settlement takes its players lowest id first, whatever order the table holds them in`() {
        val ann = player("ann")
        val bob = player("bob")
        val jdbc = JdbcTemplate(dataSource)

        standing(ann, Speed.RAPID, rating = 1500.0, gamesCount = 3)
        standing(bob, Speed.RAPID, rating = 1500.0, gamesCount = 3)

        // A write to an indexed column moves ann's row behind bob's, index
        // entries and all; a write the row can take in place keeps its slot.
        jdbc.update("update users set email = 'eg508-ann-moved@example.com' where id = ?", ann.id)

        assertThat(jdbc.queryForList("select id from users where id in (?, ?)", Long::class.java, ann.id, bob.id))
            .describedAs("the table hands back bob's row before ann's")
            .containsExactly(bob.id, ann.id)

        val annCredited = CountDownLatch(1)

        // Two fair-play credits in one transaction: ann, then — once the
        // settlement is waiting — bob. Id order, one player at a time.
        val credits =
            executor.submit<Any?> {
                inTransaction {
                    service.adjust(ann, GameVariant.CLASSIC, Speed.RAPID, points = 10, reasonGameId = "fairplay-restore-1")
                    annCredited.countDown()
                    holdUntil { someoneWaitsOnALock() }
                    service.adjust(bob, GameVariant.CLASSIC, Speed.RAPID, points = 10, reasonGameId = "fairplay-restore-2")
                }
            }

        assertThat(annCredited.await(10, TimeUnit.SECONDS)).describedAs("ann was credited").isTrue()

        val settlement = executor.submit<Any?> { inTransaction { service.settle(bob, ann, RAPID, scoreWhite = 1.0, gameId = "eg508-a") } }

        assertThat(outcome { credits.get(20, TimeUnit.SECONDS) }.exceptionOrNull()).isNull()
        assertThat(outcome { settlement.get(20, TimeUnit.SECONDS) }.exceptionOrNull()).isNull()
        assertThat(rowOf(ann, Speed.RAPID).gamesCount).isEqualTo(4)
        assertThat(rowOf(bob, Speed.RAPID).gamesCount).isEqualTo(4)
    }

    @Test
    fun `games in two categories ending at once leave the headline on the most played one`() {
        val ann = player("ann", rating = 1600)
        val bob = player("bob")
        val cid = player("cid")

        standing(ann, Speed.RAPID, rating = 1600.0, gamesCount = 5)
        standing(ann, Speed.BLITZ, rating = 1400.0, gamesCount = 2)

        val race =
            race(
                first = { win(ann, bob, "eg508-a") },
                rival = { service.settle(ann, cid, GameCategory(GameVariant.CLASSIC, Speed.BLITZ), 1.0, "eg508-b") },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        assertThat(rowOf(ann, Speed.BLITZ).gamesCount).isEqualTo(3)
        assertThat(headlineOf(ann)).isEqualTo(rowOf(ann, Speed.RAPID).rating.roundToInt())
    }

    /**
     * The headline is one column of `users`. Written as a merge of the User the
     * settlement was handed, it wrote every other column too, from whenever
     * that object was loaded — a principal from sign-in, a lobby seat from the
     * start of the request — and undid whatever had been committed since.
     */
    @Test
    fun `writing the headline leaves alone a column changed since the player was loaded`() {
        val ann = player("ann")
        val bob = player("bob")

        JdbcTemplate(dataSource).update("update users set reputation = 42 where id = ?", ann.id)

        inTransaction { win(ann, bob, "eg508-a") }

        val row = users.findById(ann.id!!).get()

        assertThat(row.reputation).isEqualTo(42)
        assertThat(row.rating).isEqualTo(rowOf(ann, Speed.RAPID).rating.roundToInt())
    }

    /**
     * Whether the headline needs writing is asked of the row, not of the User
     * the settlement was handed: that one was loaded before it, and the row may
     * have moved since.
     */
    @Test
    fun `the headline is compared with the row, not with the player the settlement was handed`() {
        val bob = player("bob")
        val headline = Glicko2.update(NEWCOMER, NEWCOMER, 1.0).rating.roundToInt()
        // Loaded holding the very headline this game gives her...
        val ann = player("ann", rating = headline)

        // ...while the row has moved on since.
        JdbcTemplate(dataSource).update("update users set rating = 1700 where id = ?", ann.id)

        inTransaction { win(ann, bob, "eg508-a") }

        assertThat(headlineOf(ann)).isEqualTo(headline)
    }

    /**
     * The frame a game ending publishes, and the games_cache entry beside it,
     * are mapped from the lobby's seated players in the settling transaction.
     * Whatever writes the headline has to leave those instances holding it.
     */
    @Test
    fun `the seats the ending frame is mapped from carry the new headline`() {
        val ann = player("ann")
        val bob = player("bob")
        val board = seatedBoard(white = ann, black = bob)
        val mapper =
            LobbyMapperImpl(
                UserMapperImpl(),
            ).also { ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java)) }

        val frame =
            inTransaction {
                val lobby = lobbies.findById(board).get()

                win(lobby.whitePlayer!!, lobby.blackPlayer!!, "eg508-a")

                mapper.mapToStompDto(lobby)
            }

        assertThat(frame.whitePlayer?.rating).isEqualTo(rowOf(ann, Speed.RAPID).rating.roundToInt()).isNotEqualTo(1500)
        assertThat(frame.blackPlayer?.rating).isEqualTo(rowOf(bob, Speed.RAPID).rating.roundToInt()).isNotEqualTo(1500)
    }

    @Test
    fun `an onboarding seed arriving while a first game is settled leaves the category that game counted in`() {
        val ann = player("ann")
        val bob = player("bob")

        val race = race(first = { win(ann, bob, "eg508-a") }, rival = { service.seed(ann, mapOf(Speed.RAPID to 1800), headline = 1800) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val row = rowOf(ann, Speed.RAPID)

        assertThat(row.gamesCount).isEqualTo(1)
        assertThat(row.rating).isEqualTo(historyOf(ann, Speed.RAPID).single().rating)
    }

    @Test
    fun `a fair-play credit arriving while a game is settled is added to the settled rating`() {
        val ann = player("ann")
        val bob = player("bob")

        standing(ann, Speed.RAPID, rating = 1500.0, gamesCount = 3)

        val race =
            race(
                first = { service.settle(ann, bob, RAPID, scoreWhite = 0.0, gameId = "eg508-a") },
                rival = { service.adjust(ann, GameVariant.CLASSIC, Speed.RAPID, points = 20, reasonGameId = "fairplay-restore-508") },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val points = historyOf(ann, Speed.RAPID)
        val row = rowOf(ann, Speed.RAPID)

        assertThat(points.map { it.gameId }).containsExactly("eg508-a", "fairplay-restore-508")
        assertThat(points[1].rating).isCloseTo(points[0].rating + 20, within(1e-9))
        assertThat(row.gamesCount).isEqualTo(4)
        assertThat(row.rating).isEqualTo(points.last().rating)
    }

    /**
     * Whatever a settlement locks, a row that merely points at the player —
     * a chat line, a ledger entry, a history point — must not queue behind it.
     * Postgres checks such a foreign key with FOR KEY SHARE on the users row,
     * which only FOR UPDATE blocks.
     */
    @Test
    fun `a row referring to the player is inserted while a settlement of theirs is still open`() {
        val ann = player("ann")
        val bob = player("bob")

        val race =
            race(
                first = { win(ann, bob, "eg508-a") },
                rival = {
                    history.save(
                        RatingHistory(
                            user = ann,
                            variant = GameVariant.CLASSIC,
                            speed = Speed.BLITZ,
                            rating = 1500.0,
                            rd = Glicko2.DEFAULT_RD,
                            volatility = Glicko2.DEFAULT_VOLATILITY,
                            gameId = "eg508-other",
                        ),
                    )
                },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()
        assertThat(race.rivalFinishedFirst).describedAs("the insert went through while the settlement held its locks").isTrue()
    }

    /** [white] beats [black] in a rapid game. */
    private fun win(
        white: User,
        black: User,
        gameId: String,
    ): RatingService.Settlement = service.settle(white, black, RAPID, scoreWhite = 1.0, gameId = gameId)

    private fun player(
        name: String,
        rating: Int = 1500,
    ): User =
        users
            .save(User(email = "eg508-$name@example.com", nickname = "eg508$name", roles = listOf(UserRole.USER), rating = rating))
            .also { players.add(it) }

    private fun standing(
        user: User,
        speed: Speed,
        rating: Double,
        gamesCount: Int,
    ) {
        userRatings.save(
            UserRating(
                user = user,
                variant = GameVariant.CLASSIC,
                speed = speed,
                rating = rating,
                gamesCount = gamesCount,
                peak = rating,
                lowest = rating,
            ),
        )
    }

    private fun rowOf(
        user: User,
        speed: Speed,
    ): UserRating = userRatings.findByUserIdAndVariantAndSpeed(user.id!!, GameVariant.CLASSIC, speed)!!

    private fun historyOf(
        user: User,
        speed: Speed,
    ): List<RatingHistory> = history.findAllByUserIdAndVariantAndSpeedOrderByCreatedAtAsc(user.id!!, GameVariant.CLASSIC, speed)

    private fun headlineOf(user: User): Int = users.findById(user.id!!).get().rating

    /** A staked rapid board with both seats taken. */
    private fun seatedBoard(
        white: User,
        black: User,
    ): String =
        lobbies
            .saveAndFlush(
                LobbyGame(
                    bet = BigDecimal("2.00"),
                    timeLimit = GameTimeLimit.LIMITED,
                    time = 600_000,
                    variant = GameVariant.CLASSIC,
                    recordable = true,
                    side = GameSideSelection.WHITE,
                    whitePlayer = white,
                    blackPlayer = black,
                    creatorNickname = white.nickname,
                    creator = white,
                    type = GameType.PUBLIC,
                ),
            ).id
            .also { boards.add(it) }

    private class Race(
        val first: Result<Any?>,
        val rival: Result<Any?>,
        /** The rival committed while the first was still holding its transaction open. */
        val rivalFinishedFirst: Boolean,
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
        val firstLetGo = AtomicBoolean(false)
        val rivalDone = AtomicBoolean(false)
        val rivalFinishedFirst = AtomicBoolean(false)

        val firstOutcome =
            executor.submit<Any?> {
                inTransaction {
                    first().also {
                        firstWorked.countDown()
                        holdUntil { rivalDone.get() || someoneWaitsOnALock() }
                        firstLetGo.set(true)
                    }
                }
            }

        assertThat(firstWorked.await(10, TimeUnit.SECONDS)).describedAs("the first settlement did its work").isTrue()

        val rivalOutcome =
            executor.submit<Any?> {
                try {
                    inTransaction { rival() }.also { rivalFinishedFirst.set(!firstLetGo.get()) }
                } finally {
                    rivalDone.set(true)
                }
            }

        return Race(
            first = outcome { firstOutcome.get(20, TimeUnit.SECONDS) },
            rival = outcome { rivalOutcome.get(20, TimeUnit.SECONDS) },
            rivalFinishedFirst = rivalFinishedFirst.get(),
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
        val RAPID = GameCategory(GameVariant.CLASSIC, Speed.RAPID)

        /** A player in their first game of a category. */
        val NEWCOMER = Glicko2Rating()
    }
}
