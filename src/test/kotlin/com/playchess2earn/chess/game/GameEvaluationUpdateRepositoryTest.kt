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

/** The targeted evaluation write behind AnalysisService.storeEvaluation, against Postgres. */
class GameEvaluationUpdateRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private fun match(round: Int) {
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

        entityManager.persist(lobby)
        entityManager.persist(
            Game(
                id = "m1",
                lobby = lobby,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
                currentRoundNumber = round,
                fen = "a position the analysis must not touch",
            ),
        )
        entityManager.flush()
        entityManager.clear()
    }

    @Test
    fun `writes the evaluation of the round it was asked about, and only that`() {
        match(round = 2)

        val updated = games.updateEvaluation("m1", 2, 907, null, 17, "d1f3", "fairy-stockfish")
        entityManager.clear()

        val game = entityManager.find(Game::class.java, "m1")

        assertThat(updated).isEqualTo(1)
        assertThat(game.evaluationCp).isEqualTo(907)
        assertThat(game.evaluationDepth).isEqualTo(17)
        assertThat(game.evaluationBestMove).isEqualTo("d1f3")
        assertThat(game.evaluationEngine).isEqualTo("fairy-stockfish")
        assertThat(game.fen).isEqualTo("a position the analysis must not touch")
    }

    @Test
    fun `an evaluation for a round that has moved on writes nothing`() {
        match(round = 3)

        val updated = games.updateEvaluation("m1", 2, 907, null, 17, "d1f3", "fairy-stockfish")
        entityManager.clear()

        assertThat(updated).isEqualTo(0)
        assertThat(entityManager.find(Game::class.java, "m1").evaluationCp).isNull()
    }
}
