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

/**
 * The games the clock index is put back in step with (EG-518): those whose
 * move clock runs, and the version each was saved at. Run against Postgres:
 * a query Spring cannot parse fails the boot, which no unit test sees.
 */
class GameClockVersionsRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var alice: User

    @BeforeEach
    fun setUp() {
        alice = users.save(User(email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER)))
    }

    private fun find() =
        games
            .findClockVersions(
                GameTimeLimit.LIMITED,
                listOf(GameStatus.PROGRESS, GameStatus.OFFER_DRAW, GameStatus.OFFER_REVERT_MOVE, GameStatus.REVERT_MOVE),
            ).associate { it.id to it.version }

    @Test
    fun `a timed board under way past both first moves is a running clock, with its version`() {
        board("running", plies = 2)
        board("offered", plies = 7, status = GameStatus.OFFER_DRAW)

        assertThat(find()).containsOnlyKeys("running", "offered")
        assertThat(find()["running"]).isEqualTo(games.findById("running").get().version)
    }

    @Test
    fun `a board before both first moves, one with no clock, or one that is over is not`() {
        board("first", plies = 1, status = GameStatus.START)
        board("takenBack", plies = 1, status = GameStatus.REVERT_MOVE)
        board("untimed", plies = 12, timeLimit = GameTimeLimit.UNLIMITED)
        board("done", plies = 30, status = GameStatus.TIMEOUT)

        assertThat(find()).isEmpty()
    }

    private fun board(
        gameId: String,
        plies: Int,
        status: GameStatus = GameStatus.PROGRESS,
        timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
    ) {
        val lobby =
            LobbyGame(
                id = gameId,
                bet = BigDecimal.ZERO,
                timeLimit = timeLimit,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = alice,
                creatorNickname = alice.nickname,
                type = GameType.PUBLIC,
                creator = alice,
            )

        entityManager.persist(lobby)
        entityManager.persist(
            Game(
                id = gameId,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = alice.nickname,
                timeLimit = timeLimit,
                status = status,
                halfMoves = plies,
            ),
        )
        entityManager.flush()
    }
}
