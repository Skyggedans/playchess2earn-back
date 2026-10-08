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
 * The order a game's moves come back in, against Postgres (EG-539).
 *
 * A move row lands on whatever page the inserting connection's backend has in
 * hand, and with two replicas' pools taking turns ply by ply, ply 2 can sit on
 * an earlier page than ply 1. A plan that reads the heap -- the Bitmap Heap
 * Scan the stand's planner picked -- returns the rows in that order. The
 * takeback read `moves` by position and kept the wrong ply: on the stand a
 * game whose rows lay e5, e4, Nf3 lost both e5 and Nf3 to a takeback of Nf3.
 */
class GameMoveOrderRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var entityManager: EntityManager

    @BeforeEach
    fun match() {
        val zoe = users.save(User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER)))
        val lobby =
            LobbyGame(
                id = GAME,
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
                id = GAME,
                lobby = lobby,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
            )

        entityManager.persist(lobby)
        entityManager.persist(game)
        // A move row belongs to a round row (moves -> game_rounds).
        entityManager.persist(GameRound(gameId = GAME, number = 1, game = game, status = GameStatus.PROGRESS))
        listOf("e2e4" to "e4", "e7e5" to "e5", "g1f3" to "Nf3").forEachIndexed { index, (uci, san) ->
            entityManager.persist(ply(game, index + 1, uci, san))
        }
        entityManager.flush()
        entityManager.clear()
    }

    @Test
    fun `a game's moves load in ply order whatever order their rows lie in`() {
        // The stand's layout: rewriting a row appends its new version after the
        // others, so e4 and then Nf3 rewritten leave e5, e4, Nf3 on the page.
        rewrite(1)
        rewrite(3)
        assertThat(heapOrder()).containsExactly(2, 1, 3)
        // With statistics the planner reads the heap for a handful of rows; an
        // empty test table could get an index scan, which returns key order and
        // would hide the problem.
        entityManager.createNativeQuery("set local enable_indexscan = off").executeUpdate()
        entityManager.createNativeQuery("set local enable_indexonlyscan = off").executeUpdate()

        val loaded = games.findById(GAME).orElseThrow()

        assertThat(loaded.moves.map { it.number }).containsExactly(1, 2, 3)
        assertThat(loaded.allMoves.map { it.uci }).containsExactly("e2e4", "e7e5", "g1f3")
    }

    private fun rewrite(number: Int) {
        entityManager
            .createNativeQuery("update moves set time = time + 1 where game_id = :game and number = :number")
            .setParameter("game", GAME)
            .setParameter("number", number)
            .executeUpdate()
    }

    private fun heapOrder(): List<Int> =
        entityManager
            .createNativeQuery("select number from moves where game_id = :game order by ctid")
            .setParameter("game", GAME)
            .resultList
            .map { (it as Number).toInt() }

    private fun ply(
        game: Game,
        number: Int,
        uci: String,
        san: String,
    ) = GameMove(
        gameId = GAME,
        roundNumber = 1,
        number = number,
        game = game,
        fromSquare = uci.take(2),
        toSquare = uci.drop(2),
        piece = if (san == "Nf3") 'N' else 'P',
        san = san,
        uci = uci,
        side = if (number % 2 == 1) GameSide.WHITE else GameSide.BLACK,
        time = number * 1_000L,
        whitePlayerTime = 300_000,
        blackPlayerTime = 300_000,
    )

    companion object {
        private const val GAME = "o1"
    }
}
