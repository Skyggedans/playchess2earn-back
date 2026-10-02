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
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal
import java.time.Instant

/**
 * The three reads behind the head-to-head panel, run against Postgres.
 *
 * Executing them is the only thing that proves anything: a JPQL `select new`
 * fails at query-compile time and at no earlier moment, and all three of these
 * project across two joins with a paired predicate that has to match a rematch
 * played with the colours the other way round.
 */
class HeadToHeadRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var h2h: HeadToHeadRepository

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
    fun `the seats of the watched board come back without loading the match`() {
        match("m1", white = zoe, black = rook)

        val seats = h2h.findSeats("m1")!!

        assertThat(seats.whitePlayerId).isEqualTo(zoe.id)
        assertThat(seats.whiteNickname).isEqualTo("zugzwang_zoe")
        assertThat(seats.blackPlayerId).isEqualTo(rook.id)
        assertThat(seats.blackNickname).isEqualTo("rook_lift")
    }

    @Test
    fun `a board played with the colours swapped is still the same pairing`() {
        match("m1", white = zoe, black = rook)
        board("m1", 1, winner = GameSide.WHITE, at = "2026-09-01T10:00:00Z")

        match("m2", white = rook, black = zoe)
        board("m2", 1, winner = GameSide.WHITE, at = "2026-09-02T10:00:00Z")

        val boards = h2h.findBoards(zoe.id!!, rook.id!!, GameStatus.FINISHED, PageRequest.of(0, 20))

        assertThat(boards).hasSize(2)
        // Newest first, and the swapped board reports rook in the white seat so
        // the service can put each player back in their own column.
        assertThat(boards.map { it.gameId }).containsExactly("m2", "m1")
        assertThat(boards.first().whitePlayerId).isEqualTo(rook.id)
        assertThat(boards.last().whitePlayerId).isEqualTo(zoe.id)
    }

    @Test
    fun `a round played with the colours swapped is read with its own seats`() {
        // One match, and the rematch swapped the colours (EG-501): round 2's row
        // says rook sat white, whatever the lobby says about who sits there now.
        match("m1", white = zoe, black = rook)
        board("m1", 1, winner = GameSide.WHITE, at = "2026-09-01T10:00:00Z", seats = zoe to rook)
        board("m1", 2, winner = GameSide.WHITE, at = "2026-09-01T10:30:00Z", seats = rook to zoe)

        val boards = h2h.findBoards(zoe.id!!, rook.id!!, GameStatus.FINISHED, PageRequest.of(0, 20))
        val outcomes = h2h.findOutcomes(zoe.id!!, rook.id!!, GameStatus.FINISHED)

        assertThat(boards.map { it.roundNumber to it.whitePlayerId }).containsExactly(2 to rook.id, 1 to zoe.id)
        assertThat(outcomes.map { it.whitePlayerId to it.blackPlayerId })
            .containsExactlyInAnyOrder(zoe.id to rook.id, rook.id to zoe.id)
    }

    @Test
    fun `an annulled board says so, in the listing and in the outcomes`() {
        match("m1", white = zoe, black = rook)
        board("m1", 1, winner = GameSide.WHITE, at = "2026-09-01T10:00:00Z", annulledBy = 31L)

        val row = h2h.findBoards(zoe.id!!, rook.id!!, GameStatus.FINISHED, PageRequest.of(0, 20)).single()
        val outcome = h2h.findOutcomes(zoe.id!!, rook.id!!, GameStatus.FINISHED).single()

        assertThat(row.annulledByCaseId).isEqualTo(31L)
        assertThat(outcome.annulledByCaseId).isEqualTo(31L)
        assertThat(outcome.gameId).isEqualTo("m1")
        assertThat(outcome.status).isEqualTo(GameStatus.RESIGN)
        assertThat(outcome.winnerSide).isEqualTo(GameSide.WHITE)
    }

    @Test
    fun `every board of a multi-round match is its own row`() {
        match("m1", white = zoe, black = rook)
        board("m1", 1, winner = GameSide.WHITE, at = "2026-09-01T10:00:00Z")
        board("m1", 2, winner = null, at = "2026-09-01T10:30:00Z")
        board("m1", 3, winner = GameSide.BLACK, at = "2026-09-01T11:00:00Z")

        val boards = h2h.findBoards(zoe.id!!, rook.id!!, GameStatus.FINISHED, PageRequest.of(0, 20))

        assertThat(boards.map { it.roundNumber }).containsExactly(3, 2, 1)
    }

    @Test
    fun `the per-board rating snapshot rides along`() {
        match("m1", white = zoe, black = rook)
        board(
            "m1",
            1,
            winner = GameSide.WHITE,
            at = "2026-09-01T10:00:00Z",
            whiteDelta = 12,
            whiteAfter = 1512,
            blackDelta = -12,
            blackAfter = 1488,
        )

        val row = h2h.findBoards(zoe.id!!, rook.id!!, GameStatus.FINISHED, PageRequest.of(0, 20)).single()

        assertThat(row.whiteRatingDelta).isEqualTo(12)
        assertThat(row.whiteRatingAfter).isEqualTo(1512)
        assertThat(row.blackRatingDelta).isEqualTo(-12)
        assertThat(row.blackRatingAfter).isEqualTo(1488)
    }

    @Test
    fun `an unfinished board is not history yet`() {
        match("m1", white = zoe, black = rook)
        board("m1", 1, winner = null, status = GameStatus.PROGRESS, at = "2026-09-01T10:00:00Z")

        assertThat(h2h.findBoards(zoe.id!!, rook.id!!, GameStatus.FINISHED, PageRequest.of(0, 20))).isEmpty()
        assertThat(h2h.findOutcomes(zoe.id!!, rook.id!!, GameStatus.FINISHED)).isEmpty()
    }

    @Test
    fun `a board against somebody else is not this pairing`() {
        val other = users.save(user("bystander"))

        match("m1", white = zoe, black = other)
        board("m1", 1, winner = GameSide.WHITE, at = "2026-09-01T10:00:00Z")

        assertThat(h2h.findBoards(zoe.id!!, rook.id!!, GameStatus.FINISHED, PageRequest.of(0, 20))).isEmpty()
    }

    @Test
    fun `the outcomes cover every board across both seatings`() {
        match("m1", white = zoe, black = rook)
        board("m1", 1, winner = GameSide.WHITE, at = "2026-09-01T10:00:00Z")
        board("m1", 2, winner = GameSide.WHITE, at = "2026-09-01T10:30:00Z")
        board("m1", 3, winner = null, at = "2026-09-01T11:00:00Z")

        match("m2", white = rook, black = zoe)
        board("m2", 1, winner = GameSide.WHITE, at = "2026-09-02T10:00:00Z")

        val outcomes = h2h.findOutcomes(zoe.id!!, rook.id!!, GameStatus.FINISHED)

        assertThat(outcomes).hasSize(4)
        assertThat(outcomes.count { it.whitePlayerId == zoe.id && it.winnerSide == GameSide.WHITE }).isEqualTo(2)
        assertThat(outcomes.count { it.whitePlayerId == zoe.id && it.winnerSide == null }).isEqualTo(1)
        assertThat(outcomes.count { it.whitePlayerId == rook.id && it.winnerSide == GameSide.WHITE }).isEqualTo(1)
    }

    @Test
    fun `the listing is capped, and it keeps the newest`() {
        match("m1", white = zoe, black = rook)
        (1..5).forEach { board("m1", it, winner = GameSide.WHITE, at = "2026-09-0${it}T10:00:00Z") }

        val boards = h2h.findBoards(zoe.id!!, rook.id!!, GameStatus.FINISHED, PageRequest.of(0, 2))

        assertThat(boards.map { it.roundNumber }).containsExactly(5, 4)
    }

    private fun user(nickname: String) = User(
        email = "$nickname@example.com",
        nickname = nickname,
        roles = listOf(UserRole.USER),
    )

    private fun match(
        gameId: String,
        white: User,
        black: User,
    ) {
        val lobby = LobbyGame(
            id = gameId,
            bet = BigDecimal.ZERO,
            time = 300_000,
            timeIncrement = 8_000,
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
                status = GameStatus.FINISH,
            ),
        )
        entityManager.flush()
    }

    @Suppress("LongParameterList")
    private fun board(
        gameId: String,
        number: Int,
        winner: GameSide?,
        at: String,
        status: GameStatus = if (winner == null) GameStatus.DRAW else GameStatus.RESIGN,
        whiteDelta: Int? = null,
        whiteAfter: Int? = null,
        blackDelta: Int? = null,
        blackAfter: Int? = null,
        seats: Pair<User, User>? = null,
        annulledBy: Long? = null,
    ) {
        val game = entityManager.find(Game::class.java, gameId)
        val round = GameRound(game = game, number = number, status = status)

        round.annulledByCaseId = annulledBy

        seats?.let { (white, black) ->
            round.whitePlayerId = white.id
            round.blackPlayerId = black.id
            round.whitePlayerNickname = white.nickname
            round.blackPlayerNickname = black.nickname
        }
        round.winnerSide = winner
        round.endedAt = Instant.parse(at)
        round.whiteRatingDelta = whiteDelta
        round.whiteRatingAfter = whiteAfter
        round.blackRatingDelta = blackDelta
        round.blackRatingAfter = blackAfter

        entityManager.persist(round)
        entityManager.flush()
        entityManager.clear()
    }
}
