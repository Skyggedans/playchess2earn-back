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
 * The seat projection the statistics panel is folded from, run against Postgres.
 *
 * The point of running it for real is the native query over the rounds
 * (EG-490): sixteen columns across four tables, read back into enums. A column
 * that does not resolve fails when the query runs and at no earlier moment, so
 * nothing short of executing it proves anything.
 */
class ProfileStatsRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var stats: ProfileStatsRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var zoe: User
    private lateinit var rook: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(user("zugzwang_zoe"))
        rook = users.save(user("rook_lift"))
    }

    @Test
    fun `a played game comes back with both sides named and the seat's own delta`() {
        board("g1", white = zoe, black = rook, winner = GameSide.WHITE, whiteDelta = 11, blackDelta = -11)

        val seat = stats.findSeats(zoe.id!!, GameStatus.FINISHED).single()

        assertThat(seat.gameId).isEqualTo("g1")
        assertThat(seat.roundNumber).isEqualTo(1)
        assertThat(seat.side).isEqualTo(GameSide.WHITE)
        assertThat(seat.opponentNickname).isEqualTo("rook_lift")
        assertThat(seat.ratingDelta).isEqualTo(11)
        assertThat(seat.winnerSide).isEqualTo(GameSide.WHITE)
        assertThat(seat.annulled).isFalse()

        val other = stats.findSeats(rook.id!!, GameStatus.FINISHED).single()

        assertThat(other.side).isEqualTo(GameSide.BLACK)
        assertThat(other.opponentNickname).isEqualTo("zugzwang_zoe")
        assertThat(other.ratingDelta).isEqualTo(-11)
    }

    @Test
    fun `an unfinished game is not history yet`() {
        board("p1", white = zoe, black = rook, winner = null, status = GameStatus.PROGRESS)

        assertThat(stats.findSeats(zoe.id!!, GameStatus.FINISHED)).isEmpty()
    }

    @Test
    fun `seats arrive oldest first, which is what the streaks depend on`() {
        board("late", white = zoe, black = rook, winner = GameSide.WHITE, at = at("2026-08-23T18:00:00Z"))
        board("early", white = zoe, black = rook, winner = GameSide.BLACK, at = at("2026-08-23T09:00:00Z"))
        board("mid", white = rook, black = zoe, winner = GameSide.WHITE, at = at("2026-08-23T12:00:00Z"))

        assertThat(stats.findSeats(zoe.id!!, GameStatus.FINISHED).map { it.gameId })
            .containsExactly("early", "mid", "late")
    }

    @Test
    fun `a game somebody else played is not in this history`() {
        val other = users.save(user("bystander"))

        board("x1", white = rook, black = other, winner = GameSide.WHITE)

        assertThat(stats.findSeats(zoe.id!!, GameStatus.FINISHED)).isEmpty()
    }

    @Test
    fun `the posting's own facts ride along — stake, type, variant and clock`() {
        board(
            "t1",
            white = zoe,
            black = rook,
            winner = GameSide.WHITE,
            bet = BigDecimal.ZERO,
            type = GameType.TOURNAMENT,
            variant = GameVariant.CRAZY_HOUSE,
            durationMs = 240_000,
        )

        val seat = stats.findSeats(zoe.id!!, GameStatus.FINISHED).single()

        // A free tournament game: the one case a stake-only reading gets wrong.
        assertThat(seat.bet).isEqualByComparingTo(BigDecimal.ZERO)
        assertThat(seat.type).isEqualTo(GameType.TOURNAMENT)
        assertThat(seat.variant).isEqualTo(GameVariant.CRAZY_HOUSE)
        assertThat(seat.timeBase).isEqualTo(300_000)
        assertThat(seat.timeIncrement).isEqualTo(8_000)
        assertThat(seat.durationMs).isEqualTo(240_000)
    }

    @Test
    fun `a forfeit is history like any other conclusion`() {
        board("f1", white = zoe, black = rook, winner = GameSide.BLACK, status = GameStatus.FORFEIT)

        assertThat(stats.findSeats(zoe.id!!, GameStatus.FINISHED).single().status)
            .isEqualTo(GameStatus.FORFEIT)
    }

    private fun at(iso: String): Date = Date.from(Instant.parse(iso))

    private fun user(nickname: String) = User(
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
        status: GameStatus = if (winner == null) GameStatus.DRAW else GameStatus.RESIGN,
        bet: BigDecimal = BigDecimal.ZERO,
        type: GameType = GameType.PUBLIC,
        variant: GameVariant = GameVariant.CLASSIC,
        durationMs: Long? = null,
        whiteDelta: Int? = null,
        blackDelta: Int? = null,
        at: Date = Date.from(Instant.parse("2026-08-23T12:00:00Z")),
    ) {
        val lobby = LobbyGame(
            id = gameId,
            bet = bet,
            time = 300_000,
            timeIncrement = 8_000,
            timeLimit = GameTimeLimit.LIMITED,
            variant = variant,
            recordable = false,
            side = GameSideSelection.RANDOM,
            whitePlayer = white,
            blackPlayer = black,
            creatorNickname = white.nickname,
            type = type,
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
                durationMs = durationMs,
                whiteRatingDelta = whiteDelta,
                blackRatingDelta = blackDelta,
            ),
        )

        entityManager.flush()

        // @UpdateTimestamp stamps updatedAt on persist, so every fixture would
        // otherwise land in the same millisecond — and the ordering these seats
        // are read in is the whole basis of the streak and session figures. A
        // bulk update is how the production backfill sets a column behind that
        // annotation too.
        entityManager
            .createNativeQuery("update games set updated_at = ?1 where id = ?2")
            .setParameter(1, at)
            .setParameter(2, gameId)
            .executeUpdate()

        entityManager.mirrorRound(gameId, endedAt = at)
        entityManager.clear()
    }
}
