package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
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
 * A player's games in a given set of statuses, from either seat.
 *
 * The presence service arms a disconnect grace window in every game this
 * returns for the in-progress statuses, and the running-games list shows
 * them. The derived query it replaced was named
 * `findAllByLobbyWhitePlayerIdOrLobbyBlackPlayerIdAndStatusIn…`, which Spring
 * Data reads as `white = ? OR (black = ? AND status IN ?)`: every game a
 * player had ever played as white came back as live, a disconnect armed a
 * window on each of them, and a rematch of one inside that window was
 * forfeited before anyone had moved.
 */
class GamePlayerGamesRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val live = GameStatus.entries.filter { it.isInProgress }

    private lateinit var alice: User
    private lateinit var bob: User

    @BeforeEach
    fun setUp() {
        alice = users.save(user("alice"))
        bob = users.save(user("bob"))
    }

    @Test
    @GameRule("GR-PRES-10")
    fun `a finished game is live for neither seat`() {
        board("finishedAsWhite", white = alice, black = bob, status = GameStatus.RESIGN)
        board("finishedAsBlack", white = bob, black = alice, status = GameStatus.DRAW)
        board("liveAsWhite", white = alice, black = bob, status = GameStatus.PROGRESS)
        board("liveAsBlack", white = bob, black = alice, status = GameStatus.START)

        val found = games.findAllOfPlayer(alice.id!!, live)

        assertThat(found).extracting<String> { it.id }.containsExactlyInAnyOrder("liveAsWhite", "liveAsBlack")
    }

    // ---------------------------------------------------------------- fixtures

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    private fun board(
        gameId: String,
        white: User,
        black: User,
        status: GameStatus,
    ) {
        val lobby =
            LobbyGame(
                id = gameId,
                bet = BigDecimal.ZERO,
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
            ),
        )

        entityManager.flush()
    }
}
