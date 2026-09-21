package com.playchess2earn.chess.game

import com.playchess2earn.chess.backfill.Change
import com.playchess2earn.chess.backfill.Plan
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import java.math.BigDecimal
import java.util.Optional

/**
 * What the series-score backfill plans from what the repository hands it —
 * one raise per miscounted match, never a lowering — and what applying the
 * plan writes: the targeted counter update and the cached frame dropped so
 * the next SUBSCRIBE reads the corrected score.
 */
class SeriesScoreBackfillTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val gamesCache = mock(Cache::class.java)
    private val cacheManager =
        mock(CacheManager::class.java).also {
            given(it.getCache("games_cache")).willReturn(gamesCache)
        }
    private val backfill = SeriesScoreBackfill(gameRepository, gameRoundRepository, cacheManager)

    private fun game(id: String): Game {
        val creator = mock(User::class.java)

        return Game(
            id = id,
            lobby =
                LobbyGame(
                    id = id,
                    bet = BigDecimal.ZERO,
                    timeLimit = GameTimeLimit.UNLIMITED,
                    variant = GameVariant.CLASSIC,
                    recordable = false,
                    side = GameSideSelection.RANDOM,
                    creatorNickname = "u1",
                    type = GameType.PUBLIC,
                    creator = creator,
                ),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.UNLIMITED,
            status = GameStatus.FINISH,
        )
    }

    private fun round(
        game: Game,
        number: Int,
        status: GameStatus,
        winner: GameSide?,
    ) = GameRound(game = game, number = number, status = status).also { it.winnerSide = winner }

    private fun candidate(
        game: Game,
        rounds: List<GameRound>,
    ) {
        given(gameRepository.findMiscountedSeriesScore(GameStatus.FINISHED)).willReturn(listOf(game.id))
        given(gameRepository.findById(game.id)).willReturn(Optional.of(game))
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc(game.id)).willReturn(rounds)
    }

    @Test
    fun `each miscounted match is planned the wins its decisive rounds show`() {
        val game = game("m1")

        candidate(
            game,
            listOf(
                round(game, 1, GameStatus.RESIGN, GameSide.WHITE),
                round(game, 2, GameStatus.DRAW, null),
                round(game, 3, GameStatus.FINISH, GameSide.WHITE),
                round(game, 4, GameStatus.TIMEOUT, GameSide.BLACK),
                // The round in play has no winner yet and is not a result.
                round(game, 5, GameStatus.PROGRESS, null),
            ),
        )

        val plan = backfill.plan()

        assertThat(plan.examined).isEqualTo(1)
        assertThat(plan.changes).containsExactly(Change("m1", mapOf("white" to 0, "black" to 0), mapOf("white" to 2, "black" to 1)))
        verify(gameRepository, never()).updateSeriesScore(anyString(), anyInt(), anyInt())
    }

    @Test
    fun `applying the plan writes the counters and drops the cached frame`() {
        val plan = Plan(listOf(Change("m1", mapOf("white" to 0, "black" to 0), mapOf("white" to 2, "black" to 1))), 1)

        val applied = backfill.apply(plan)

        assertThat(applied).isEqualTo(plan.changes)
        verify(gameRepository).updateSeriesScore("m1", white = 2, black = 1)
        verify(gamesCache).evict("m1")
    }

    @Test
    fun `a match whose rows undercount it is never lowered`() {
        // Rounds exist since V2 (2026-05-28); every match from before has one
        // seeded row carrying its final result. A series stored 2 – 1 with one
        // row saying WHITE is not miscounted — its record is incomplete. The
        // bug being repaired only ever undercounted, so a repair never lowers.
        val game = game("m1").copy(whitePlayerScore = 2, blackPlayerScore = 1)

        candidate(game, listOf(round(game, 1, GameStatus.RESIGN, GameSide.WHITE)))

        val plan = backfill.plan()

        assertThat(plan.changes).isEmpty()
        assertThat(plan.examined).isEqualTo(1)
    }

    @Test
    fun `a side that already counts higher than its rows keeps its count`() {
        // Half-recorded history on one side only: raise what the rows prove,
        // keep what they cannot.
        val game = game("m1").copy(whitePlayerScore = 3, blackPlayerScore = 0)

        candidate(
            game,
            listOf(
                round(game, 1, GameStatus.RESIGN, GameSide.WHITE),
                round(game, 2, GameStatus.FINISH, GameSide.BLACK),
            ),
        )

        assertThat(
            backfill.plan().changes,
        ).containsExactly(Change("m1", mapOf("white" to 3, "black" to 0), mapOf("white" to 3, "black" to 1)))
    }

    @Test
    fun `nothing to fix plans nothing`() {
        given(gameRepository.findMiscountedSeriesScore(GameStatus.FINISHED)).willReturn(emptyList())

        assertThat(backfill.plan()).isEqualTo(Plan.NOTHING)
    }
}
