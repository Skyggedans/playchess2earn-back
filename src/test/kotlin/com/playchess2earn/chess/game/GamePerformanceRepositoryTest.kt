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
 * The per-game rows a performance panel is built from, run against Postgres.
 *
 * Native SQL with a `UNION ALL`, a boolean-expression alias and a `coalesce`
 * inside the window predicate — none of which an in-memory database agrees with
 * Postgres about. What is pinned here is the sign of each seat's delta, and the
 * deliberate split between the money population and the games-played one.
 */
class GamePerformanceRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var performance: GamePerformanceRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val windowStart: Instant = Instant.parse("2026-08-23T00:00:00Z")
    private val windowEnd: Instant = Instant.parse("2026-08-24T00:00:00Z")
    private val noon: Date = Date.from(Instant.parse("2026-08-23T12:00:00Z"))

    private val finished = GameStatus.FINISHED.map { it.name }

    private lateinit var zoe: User
    private lateinit var rook: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(user("zugzwang_zoe"))
        rook = users.save(user("rook_lift"))
    }

    @Test
    fun `the winner banks the stake less the rake`() {
        board("w1", white = zoe, black = rook, winner = GameSide.WHITE, stake = BigDecimal("100"), rake = BigDecimal("5"))

        assertThat(rowsFor(zoe)).singleElement().satisfies({
            assertThat(it.delta).isEqualByComparingTo("95")
            assertThat(it.won).isTrue()
        })
    }

    @Test
    fun `the loser is down their whole stake, rake and all`() {
        board("l1", white = zoe, black = rook, winner = GameSide.WHITE, stake = BigDecimal("100"), rake = BigDecimal("5"))

        assertThat(rowsFor(rook)).singleElement().satisfies({
            assertThat(it.delta).isEqualByComparingTo("-100")
            assertThat(it.won).isFalse()
        })
    }

    @Test
    fun `a draw moves no money but is still a game played`() {
        board("d1", white = zoe, black = rook, winner = null, stake = BigDecimal("40"), rake = BigDecimal.ZERO)

        assertThat(rowsFor(zoe)).singleElement().satisfies({
            assertThat(it.delta).isEqualByComparingTo("0")
            // Null, not false: a draw is neither won nor lost, and the caller
            // counts the three populations apart.
            assertThat(it.won).isNull()
        })
    }

    @Test
    fun `a casual game counts as played and contributes nothing to the money`() {
        board("c1", white = zoe, black = rook, winner = GameSide.WHITE, stake = null, rake = null, bet = BigDecimal.ZERO)

        assertThat(rowsFor(zoe)).singleElement().satisfies({
            assertThat(it.delta).isEqualByComparingTo("0")
            assertThat(it.won).isTrue()
        })
    }

    @Test
    fun `a reckoned result counts even though the ledger has not moved`() {
        // `settled` records the ledger movement, and it is false for every game
        // while money.enforce is off. The stake, rake and winner are stamped
        // regardless, and the delta is made of those.
        board(
            "u1",
            white = zoe,
            black = rook,
            winner = GameSide.WHITE,
            stake = BigDecimal("100"),
            rake = BigDecimal("5"),
            settled = false,
        )

        assertThat(rowsFor(zoe)).singleElement().satisfies({
            assertThat(it.delta).isEqualByComparingTo("95")
        })
    }

    @Test
    fun `a game settled a second before the window is outside it`() {
        board(
            "y1",
            white = zoe,
            black = rook,
            winner = GameSide.WHITE,
            stake = BigDecimal("100"),
            rake = BigDecimal.ZERO,
            settledAt = Date.from(windowStart.minusSeconds(1)),
        )

        assertThat(rowsFor(zoe)).isEmpty()
    }

    @Test
    fun `the rating delta comes back on the seat that earned it`() {
        board(
            "r1",
            white = zoe,
            black = rook,
            winner = GameSide.WHITE,
            stake = BigDecimal("10"),
            rake = BigDecimal.ZERO,
            whiteRatingDelta = 11,
            blackRatingDelta = -11,
        )

        assertThat(rowsFor(zoe).single().ratingDelta).isEqualTo(11)
        assertThat(rowsFor(rook).single().ratingDelta).isEqualTo(-11)
    }

    @Test
    fun `both seats of the same game are found, oldest first`() {
        board(
            "o1",
            white = zoe,
            black = rook,
            winner = GameSide.WHITE,
            stake = BigDecimal("10"),
            rake = BigDecimal.ZERO,
            settledAt = Date.from(Instant.parse("2026-08-23T09:00:00Z")),
        )
        board(
            "o2",
            white = rook,
            black = zoe,
            winner = GameSide.WHITE,
            stake = BigDecimal("20"),
            rake = BigDecimal.ZERO,
            settledAt = Date.from(Instant.parse("2026-08-23T15:00:00Z")),
        )

        assertThat(rowsFor(zoe)).extracting<BigDecimal> { it.delta }
            .usingElementComparator(BigDecimal::compareTo)
            .containsExactly(BigDecimal("10"), BigDecimal("-20"))
    }

    // ---------------------------------------------------------------- fixtures

    private fun rowsFor(user: User): List<PerformanceGameRow> =
        performance.findUserGamesBetween(
            userId = user.id!!,
            finishedStatuses = finished,
            from = Date.from(windowStart),
            to = Date.from(windowEnd),
        )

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
        winner: GameSide?,
        stake: BigDecimal?,
        rake: BigDecimal?,
        bet: BigDecimal = stake ?: BigDecimal.ZERO,
        settled: Boolean? = stake?.let { true },
        settledAt: Date? = noon,
        whiteRatingDelta: Int? = null,
        blackRatingDelta: Int? = null,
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
                status = if (winner == null) GameStatus.DRAW else GameStatus.RESIGN,
                winnerSide = winner,
                stakeAmount = stake,
                rakeAmount = rake,
                settled = settled,
                settledAt = settledAt,
                whiteRatingDelta = whiteRatingDelta,
                blackRatingDelta = blackRatingDelta,
            ),
        )

        entityManager.flush()
        entityManager.mirrorRound(gameId)
    }
}
