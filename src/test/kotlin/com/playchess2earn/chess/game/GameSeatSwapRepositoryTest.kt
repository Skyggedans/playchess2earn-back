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
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * Every rematch swaps the seats (EG-501), and the lobby row is where the seats
 * live: the money, the rating, the first-move deadline and the disconnect
 * rules all read who sits white from it. The swap reaches it through the
 * game's cascade — this pins that it does, on the engine production runs.
 */
class GameSeatSwapRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    @Test
    fun `a game saved with its seats swapped swaps them on its lobby row`() {
        val alice = users.save(user("alice"))
        val bob = users.save(user("bob"))
        val lobby =
            LobbyGame(
                id = "g1",
                bet = BigDecimal.TEN,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.WHITE,
                whitePlayer = alice,
                blackPlayer = bob,
                creatorNickname = alice.nickname,
                type = GameType.PUBLIC,
                creator = alice,
            )

        entityManager.persist(lobby)
        entityManager.persist(
            Game(
                id = "g1",
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = alice.nickname,
                blackPlayerNickname = bob.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.RESIGN,
                currentRoundNumber = 1,
            ),
        )
        entityManager.flush()
        entityManager.clear()

        val loaded = entityManager.find(Game::class.java, "g1")

        entityManager.merge(loaded.withSeatsSwapped())
        entityManager.flush()
        entityManager.clear()

        val row = entityManager.find(LobbyGame::class.java, "g1")
        val game = entityManager.find(Game::class.java, "g1")

        assertThat(row.whitePlayer?.id).isEqualTo(bob.id)
        assertThat(row.blackPlayer?.id).isEqualTo(alice.id)
        assertThat(game.whitePlayerNickname).isEqualTo("bob")
        assertThat(game.blackPlayerNickname).isEqualTo("alice")
    }
}
