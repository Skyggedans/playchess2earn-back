package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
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
 * The boards the capture monitor watches (GR-PRES-17, EG-639): every recorded
 * board outside tournaments whose round is being played, with the seats of
 * that round. An Off board, an arena board and a round that has ended are
 * never polled.
 */
class CaptureBoardRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var alice: User
    private lateinit var bob: User

    private val inProgress = GameStatus.entries.filter { it.isInProgress }

    @BeforeEach
    fun setUp() {
        alice = users.save(user("alice"))
        bob = users.save(user("bob"))
    }

    @Test
    fun `only live Full boards outside tournaments are watched, with the seats of the round being played`() {
        game(board("public", white = alice, black = bob), GameStatus.PROGRESS)
        // A rematch: round 2, the seats swapped.
        game(board("challenge", white = bob, black = alice, type = GameType.CHALLENGE), GameStatus.START, round = 2)
        game(board("off", white = alice, black = bob, recordable = false), GameStatus.PROGRESS)
        game(board("arena", white = alice, black = bob, type = GameType.TOURNAMENT), GameStatus.PROGRESS)
        game(board("ended", white = alice, black = bob), GameStatus.FINISH)

        val watched = games.findCaptureBoards(inProgress, GameType.TOURNAMENT)

        assertThat(watched).containsExactlyInAnyOrder(
            CaptureBoard(gameId = "public", roundNumber = 1, whiteUserId = alice.id!!, blackUserId = bob.id!!),
            CaptureBoard(gameId = "challenge", roundNumber = 2, whiteUserId = bob.id!!, blackUserId = alice.id!!),
        )
    }

    @Test
    fun `one board is found by its id while it is watched`() {
        game(board("public", white = alice, black = bob), GameStatus.OFFER_DRAW)
        game(board("off", white = alice, black = bob, recordable = false), GameStatus.PROGRESS)
        game(board("arena", white = alice, black = bob, type = GameType.TOURNAMENT), GameStatus.PROGRESS)
        game(board("ended", white = alice, black = bob), GameStatus.RESIGN)

        assertThat(games.findCaptureBoard("public", inProgress, GameType.TOURNAMENT))
            .isEqualTo(CaptureBoard(gameId = "public", roundNumber = 1, whiteUserId = alice.id!!, blackUserId = bob.id!!))
        assertThat(games.findCaptureBoard("off", inProgress, GameType.TOURNAMENT)).isNull()
        assertThat(games.findCaptureBoard("arena", inProgress, GameType.TOURNAMENT)).isNull()
        assertThat(games.findCaptureBoard("ended", inProgress, GameType.TOURNAMENT)).isNull()
        assertThat(games.findCaptureBoard("missing", inProgress, GameType.TOURNAMENT)).isNull()
    }

    // ---------------------------------------------------------------- fixtures

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    private fun board(
        id: String,
        white: User,
        black: User,
        recordable: Boolean = true,
        type: GameType = GameType.PUBLIC,
    ): LobbyGame {
        val lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal.TEN,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = recordable,
                side = GameSideSelection.RANDOM,
                whitePlayer = white,
                blackPlayer = black,
                status = LobbyGameStatus.ACCEPTED,
                creatorNickname = alice.nickname,
                acceptedNickname = bob.nickname,
                type = type,
                creator = alice,
            )

        entityManager.persist(lobby)
        entityManager.flush()

        return lobby
    }

    private fun game(
        lobby: LobbyGame,
        status: GameStatus,
        round: Int = 1,
    ) {
        entityManager.persist(
            Game(
                id = lobby.id,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = lobby.whitePlayer?.nickname,
                blackPlayerNickname = lobby.blackPlayer?.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                currentRoundNumber = round,
            ),
        )

        entityManager.flush()
    }
}
