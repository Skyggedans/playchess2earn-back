package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The Watch hub's rail, run against the engine that serves it.
 *
 * Nothing else in the suite executes these: they are native SQL with a
 * `FILTER`, a `UNION ALL` and a boolean-expression alias, none of which an
 * in-memory database agrees with Postgres about. The two windows and the sign
 * of each player's delta are the whole feature, so they are what is pinned.
 */
class WatchHighlightsRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var highlights: WatchHighlightsRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val now: Instant = Instant.parse("2026-08-23T12:00:00Z")

    /** The pool window: everything settled after this counts. */
    private val dayAgo: Date = Date.from(now.minusSeconds(24 * 3600))

    /** The earnings window. */
    private val midnight: Date = Date.from(Instant.parse("2026-08-23T00:00:00Z"))

    private val running = GameStatus.entries.filter { it.isInProgress }.map { it.name }
    private val finished = GameStatus.FINISHED.map { it.name }

    private lateinit var zoe: User
    private lateinit var rook: User
    private lateinit var tilt: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(user("zugzwang_zoe"))
        rook = users.save(user("rook_lift"))
        tilt = users.save(user("tilt_proof"))
    }

    // ------------------------------------------------------------- top pools

    @Test
    fun `a running board is a top pool whatever the window says`() {
        board("live1", zoe, rook, bet = BigDecimal("50"), status = GameStatus.PROGRESS)

        val rows = highlights.findTopPools(running, finished, Date.from(now), 5)

        assertThat(rows).singleElement().satisfies({
            assertThat(it.gameId).isEqualTo("live1")
            assertThat(it.pool).isEqualByComparingTo("100")
            assertThat(it.live).isTrue()
            assertThat(it.variant).isEqualTo("CLASSIC")
        })
    }

    @Test
    fun `a board that settled inside the window is listed, and marked finished`() {
        board(
            "done1",
            zoe,
            rook,
            bet = BigDecimal("70"),
            status = GameStatus.RESIGN,
            settledAt = Date.from(now.minusSeconds(3600)),
        )

        val rows = highlights.findTopPools(running, finished, dayAgo, 5)

        assertThat(rows).singleElement().satisfies({
            assertThat(it.gameId).isEqualTo("done1")
            assertThat(it.live).isFalse()
        })
    }

    @Test
    fun `a board that settled before the window has dropped off`() {
        board(
            "old1",
            zoe,
            rook,
            bet = BigDecimal("900"),
            status = GameStatus.RESIGN,
            // One second the wrong side of the boundary.
            settledAt = Date.from(now.minusSeconds(24 * 3600 + 1)),
        )

        assertThat(highlights.findTopPools(running, finished, dayAgo, 5)).isEmpty()
    }

    @Test
    fun `a casual board has no pool to be top of`() {
        board("free1", zoe, rook, bet = BigDecimal.ZERO, status = GameStatus.PROGRESS)

        assertThat(highlights.findTopPools(running, finished, dayAgo, 5)).isEmpty()
    }

    @Test
    fun `pools rank by prize, biggest first, and stop at the limit`() {
        board("p1", zoe, rook, bet = BigDecimal("10"), status = GameStatus.PROGRESS)
        board("p2", zoe, rook, bet = BigDecimal("500"), status = GameStatus.PROGRESS)
        board("p3", zoe, rook, bet = BigDecimal("100"), status = GameStatus.PROGRESS)

        val rows = highlights.findTopPools(running, finished, dayAgo, 2)

        assertThat(rows).extracting<String> { it.gameId }.containsExactly("p2", "p3")
    }

    // ----------------------------------------------------------- top earners

    @Test
    fun `the winner banks the stake less the rake, and the loser is down theirs`() {
        board(
            "e1",
            white = zoe,
            black = rook,
            bet = BigDecimal("100"),
            status = GameStatus.RESIGN,
            winner = GameSide.WHITE,
            stake = BigDecimal("100"),
            rake = BigDecimal("5"),
            settledAt = Date.from(now.minusSeconds(3600)),
        )

        val rows = highlights.findTopEarners(finished, midnight, 5)

        // rook_lift is out by 100 and so is not a top earner at all.
        assertThat(rows).singleElement().satisfies({
            assertThat(it.nickname).isEqualTo("zugzwang_zoe")
            assertThat(it.profit).isEqualByComparingTo("95")
            assertThat(it.games).isEqualTo(1)
            assertThat(it.wins).isEqualTo(1)
        })
    }

    @Test
    fun `a draw pays nobody but still counts as a game played`() {
        board(
            "w1",
            white = zoe,
            black = rook,
            bet = BigDecimal("100"),
            status = GameStatus.RESIGN,
            winner = GameSide.WHITE,
            stake = BigDecimal("100"),
            rake = BigDecimal("5"),
            settledAt = Date.from(now.minusSeconds(7200)),
        )
        board(
            "d1",
            white = zoe,
            black = tilt,
            bet = BigDecimal("40"),
            status = GameStatus.DRAW,
            winner = null,
            stake = BigDecimal("40"),
            rake = BigDecimal.ZERO,
            settledAt = Date.from(now.minusSeconds(3600)),
        )

        val zoeRow = highlights.findTopEarners(finished, midnight, 5).single { it.nickname == "zugzwang_zoe" }

        assertThat(zoeRow.profit).isEqualByComparingTo("95")
        assertThat(zoeRow.games).isEqualTo(2)
        assertThat(zoeRow.wins).isEqualTo(1)
    }

    @Test
    fun `a player who is down on the day is not a top earner`() {
        board(
            "l1",
            white = zoe,
            black = rook,
            bet = BigDecimal("100"),
            status = GameStatus.RESIGN,
            winner = GameSide.WHITE,
            stake = BigDecimal("100"),
            rake = BigDecimal("5"),
            settledAt = Date.from(now.minusSeconds(7200)),
        )
        board(
            "l2",
            white = rook,
            black = zoe,
            bet = BigDecimal("500"),
            status = GameStatus.TIMEOUT,
            winner = GameSide.WHITE,
            stake = BigDecimal("500"),
            rake = BigDecimal("25"),
            settledAt = Date.from(now.minusSeconds(3600)),
        )

        val rows = highlights.findTopEarners(finished, midnight, 5)

        // zoe is +95 then -500; only rook_lift is up.
        assertThat(rows).extracting<String> { it.nickname }.containsExactly("rook_lift")
    }

    @Test
    fun `yesterday's winnings do not count towards today`() {
        board(
            "y1",
            white = zoe,
            black = rook,
            bet = BigDecimal("100"),
            status = GameStatus.RESIGN,
            winner = GameSide.WHITE,
            stake = BigDecimal("100"),
            rake = BigDecimal("5"),
            settledAt = Date.from(Instant.parse("2026-08-22T23:59:59Z")),
        )

        assertThat(highlights.findTopEarners(finished, midnight, 5)).isEmpty()
    }

    @Test
    fun `a reckoned result counts even though the ledger has not moved`() {
        // `settled` says the ledger moved, and it is false for every game while
        // money.enforce is off -- which is every deployment until deposits ship.
        // The stake, the rake and the winner are stamped either way, and they are
        // what this rail is made of.
        board(
            "u1",
            white = zoe,
            black = rook,
            bet = BigDecimal("100"),
            status = GameStatus.RESIGN,
            winner = GameSide.WHITE,
            stake = BigDecimal("100"),
            rake = BigDecimal("5"),
            settled = false,
            settledAt = Date.from(now.minusSeconds(3600)),
        )

        assertThat(highlights.findTopEarners(finished, midnight, 5)).singleElement().satisfies({
            assertThat(it.nickname).isEqualTo("zugzwang_zoe")
            assertThat(it.profit).isEqualByComparingTo("95")
        })
    }

    @Test
    fun `a casual game is not money and does not count`() {
        board(
            "c1",
            white = zoe,
            black = rook,
            bet = BigDecimal.ZERO,
            status = GameStatus.RESIGN,
            winner = GameSide.WHITE,
            stake = BigDecimal.ZERO,
            rake = BigDecimal.ZERO,
            settledAt = Date.from(now.minusSeconds(3600)),
        )

        assertThat(highlights.findTopEarners(finished, midnight, 5)).isEmpty()
    }

    @Test
    fun `earners rank by profit and stop at the limit`() {
        winFor(zoe, "r1", BigDecimal("400"))
        winFor(rook, "r2", BigDecimal("100"))
        winFor(tilt, "r3", BigDecimal("250"))

        val rows = highlights.findTopEarners(finished, midnight, 2)

        assertThat(rows).extracting<String> { it.nickname }
            .containsExactly("zugzwang_zoe", "tilt_proof")
    }

    // ---------------------------------------------------------------- fixtures

    private fun winFor(winner: User, gameId: String, amount: BigDecimal) {
        board(
            gameId,
            white = winner,
            black = users.save(user("opponent_$gameId")),
            bet = amount,
            status = GameStatus.RESIGN,
            winner = GameSide.WHITE,
            stake = amount,
            rake = BigDecimal.ZERO,
            settledAt = Date.from(now.minusSeconds(3600)),
        )
    }

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    @Suppress("LongParameterList")
    private fun board(
        gameId: String,
        white: User,
        black: User,
        bet: BigDecimal,
        status: GameStatus,
        winner: GameSide? = null,
        stake: BigDecimal? = null,
        rake: BigDecimal? = null,
        settled: Boolean? = stake?.let { true },
        settledAt: Date? = null,
    ) {
        val lobby =
            LobbyGame(
                id = gameId,
                bet = bet,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = white,
                blackPlayer = black,
                creatorNickname = white.nickname,
                type = GameType.PUBLIC,
                creator = white,
            )

        entityManager.persist(lobby)

        entityManager.persist(
            Game(
                id = gameId,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                winnerSide = winner,
                stakeAmount = stake,
                rakeAmount = rake,
                settled = settled,
                settledAt = settledAt,
            ),
        )

        entityManager.flush()
        entityManager.mirrorRound(gameId)
    }
}
