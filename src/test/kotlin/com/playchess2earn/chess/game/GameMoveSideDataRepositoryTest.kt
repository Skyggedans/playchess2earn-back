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
 * A move's side data — its engine evaluation and its offset into the round's
 * recording — is written after the move, by somebody else: the analysis
 * service, the recording webhook. `GameService.saveGame` merges the game back
 * whole, and the cascade carries every move along with it, so a snapshot taken
 * before the side data landed wrote its older (null) values back over them
 * (EG-457). The columns are written only by their targeted updates now; the
 * entity cannot update them.
 */
class GameMoveSideDataRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var game: Game

    @BeforeEach
    fun board() {
        val zoe = users.save(User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER)))
        val lobby =
            LobbyGame(
                id = "s1",
                bet = BigDecimal.ZERO,
                time = 300_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = true,
                side = GameSideSelection.RANDOM,
                creatorNickname = zoe.nickname,
                type = GameType.PUBLIC,
                creator = zoe,
            )

        game =
            Game(
                id = "s1",
                lobby = lobby,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
            )

        entityManager.persist(lobby)
        entityManager.persist(game)
        // A move row belongs to a round row (moves -> game_rounds).
        entityManager.persist(GameRound(gameId = "s1", number = 1, game = game, status = GameStatus.PROGRESS))
        entityManager.persist(ply(number = 1, time = 10_000))
        entityManager.flush()
        entityManager.clear()
    }

    private fun ply(
        number: Int,
        time: Long,
        videoOffsetMs: Long? = null,
    ) = GameMove(
        gameId = "s1",
        roundNumber = 1,
        number = number,
        // Managed, whether or not the context was cleared since the board was set up.
        game = entityManager.getReference(Game::class.java, "s1"),
        fromSquare = if (number == 1) "e2" else "e7",
        toSquare = if (number == 1) "e4" else "e5",
        piece = 'P',
        san = if (number == 1) "e4" else "e5",
        uci = if (number == 1) "e2e4" else "e7e5",
        side = if (number == 1) GameSide.WHITE else GameSide.BLACK,
        time = time,
        whitePlayerTime = 300_000,
        blackPlayerTime = 300_000,
        videoOffsetMs = videoOffsetMs,
    )

    /** The board as a move transaction holds it: loaded with its moves, then detached. */
    private fun staleSnapshot(): Game {
        val snapshot = games.findById("s1").orElseThrow()

        assertThat(snapshot.allMoves).hasSize(1)
        entityManager.clear()

        return snapshot
    }

    /** What `saveGame` does with it: merge the whole game back and flush. */
    private fun mergeBack(snapshot: Game) {
        entityManager.merge(snapshot)
        entityManager.flush()
        entityManager.clear()
    }

    private fun moves(): List<GameMove> =
        games
            .findById("s1")
            .orElseThrow()
            .allMoves
            .sortedBy { it.number }

    @Test
    fun `a stale snapshot merged back keeps the evaluation written since`() {
        val snapshot = staleSnapshot()

        games.updateMoveEvaluation("s1", 1, 1, cp = 35, mate = null, depth = 18, bestMove = "e7e5", engine = "sf")
        entityManager.clear()

        // The update landed; the snapshot still has the move without it.
        assertThat(moves().single().evaluationCp).isEqualTo(35)
        assertThat(snapshot.allMoves.single().evaluationCp).isNull()
        entityManager.clear()

        mergeBack(snapshot)

        val move = moves().single()

        assertThat(move.evaluationCp).isEqualTo(35)
        assertThat(move.evaluationDepth).isEqualTo(18)
        assertThat(move.evaluationBestMove).isEqualTo("e7e5")
        assertThat(move.evaluationEngine).isEqualTo("sf")
    }

    @Test
    fun `a stale snapshot merged back keeps the video offset stamped since`() {
        val snapshot = staleSnapshot()

        games.backfillVideoOffsets("s1", 1, startedAtMs = 4_000)
        entityManager.clear()

        assertThat(moves().single().videoOffsetMs).isEqualTo(6_000)
        entityManager.clear()

        mergeBack(snapshot)

        assertThat(moves().single().videoOffsetMs).isEqualTo(6_000)
    }

    @Test
    fun `the backfill stamps only moves without an offset, and never below zero`() {
        entityManager.persist(ply(number = 2, time = 12_000, videoOffsetMs = 777))
        entityManager.flush()
        entityManager.clear()

        // Started after the first move: that one sits at the start of the video.
        games.backfillVideoOffsets("s1", 1, startedAtMs = 11_000)
        entityManager.clear()

        assertThat(moves().map { it.videoOffsetMs }).containsExactly(0L, 777L)
    }

    @Test
    fun `a move played with the recording running is inserted with its offset`() {
        // The move path computes the offset itself when the start is known, so the
        // column stays insertable even though the entity cannot update it.
        entityManager.persist(ply(number = 2, time = 12_000, videoOffsetMs = 2_000))
        entityManager.flush()
        entityManager.clear()

        assertThat(moves().last().videoOffsetMs).isEqualTo(2_000)
    }
}
