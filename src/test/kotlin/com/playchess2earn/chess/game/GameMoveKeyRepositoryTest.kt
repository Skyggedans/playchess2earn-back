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
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * What two copies of one move actually raise, against Postgres.
 *
 * GameService.refusingStaleState turns the collision of two identical move rows
 * into GAME_STATE_STALE by recognising the `moves` primary key in the exception's
 * cause chain ([isCollidingMoveRow]). Every unit test hands it a hand-built
 * exception; this is the one place the predicate meets the exception the
 * EntityManager's own flush really throws for that key.
 */
class GameMoveKeyRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    @BeforeEach
    fun match() {
        val zoe = users.save(User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER)))
        val lobby =
            LobbyGame(
                id = "m1",
                bet = BigDecimal.ZERO,
                time = 300_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = zoe.nickname,
                type = GameType.PUBLIC,
                creator = zoe,
            )

        val game =
            Game(
                id = "m1",
                lobby = lobby,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
            )

        entityManager.persist(lobby)
        entityManager.persist(game)
        // A move row belongs to a round row (moves -> game_rounds).
        entityManager.persist(GameRound(gameId = "m1", number = 1, game = game, status = GameStatus.PROGRESS))
        entityManager.flush()
        entityManager.clear()
    }

    private fun ply(game: Game) =
        GameMove(
            gameId = "m1",
            roundNumber = 1,
            number = 1,
            game = game,
            fromSquare = "e2",
            toSquare = "e4",
            piece = 'P',
            san = "e4",
            uci = "e2e4",
            side = GameSide.WHITE,
            time = 0L,
            whitePlayerTime = 300_000,
            blackPlayerTime = 300_000,
        )

    @Test
    fun `a second row for the same ply is refused by the moves key, and the refusal is recognised`() {
        // The race, in one session: the first copy's row is committed to the
        // context and flushed; the second copy arrives with a clear context and
        // computes the same key. Its INSERT is what Postgres refuses.
        entityManager.persist(ply(entityManager.find(Game::class.java, "m1")))
        entityManager.flush()
        entityManager.clear()

        entityManager.persist(ply(entityManager.getReference(Game::class.java, "m1")))

        assertThatThrownBy { entityManager.flush() }.matches({ it.isCollidingMoveRow() }, "names the moves key")
    }
}
