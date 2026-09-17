package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import java.math.BigDecimal

/**
 * What the boot-time backfill does with what the repository hands it: one
 * targeted counter write per miscounted match, and the cached frame of that
 * match dropped so the next SUBSCRIBE reads the corrected score.
 */
class SeriesScoreBackfillRunnerTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val gamesCache = mock(Cache::class.java)

    private val cacheManager =
        mock(CacheManager::class.java).also {
            given(it.getCache(anyString())).willReturn(gamesCache)
        }

    private val runner = SeriesScoreBackfillRunner(gameRepository, gameRoundRepository, cacheManager)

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

    @Test
    fun `each miscounted match gets the wins its decisive rounds show`() {
        val game = game("m1")

        given(gameRepository.findMiscountedSeriesScore(GameStatus.FINISHED)).willReturn(listOf("m1"))
        given(gameRepository.findById("m1")).willReturn(java.util.Optional.of(game))
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc("m1")).willReturn(
            listOf(
                round(game, 1, GameStatus.RESIGN, GameSide.WHITE),
                round(game, 2, GameStatus.DRAW, null),
                round(game, 3, GameStatus.FINISH, GameSide.WHITE),
                round(game, 4, GameStatus.TIMEOUT, GameSide.BLACK),
                // The round in play has no winner yet and is not a result.
                round(game, 5, GameStatus.PROGRESS, null),
            ),
        )

        runner.run(DefaultApplicationArguments())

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

        given(gameRepository.findMiscountedSeriesScore(GameStatus.FINISHED)).willReturn(listOf("m1"))
        given(gameRepository.findById("m1")).willReturn(java.util.Optional.of(game))
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc("m1")).willReturn(
            listOf(round(game, 1, GameStatus.RESIGN, GameSide.WHITE)),
        )

        runner.run(DefaultApplicationArguments())

        verify(
            gameRepository,
            never(),
        ).updateSeriesScore(anyString(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt())
        verify(gamesCache, never()).evict(anyString())
    }

    @Test
    fun `a side that already counts higher than its rows keeps its count`() {
        // Half-recorded history on one side only: raise what the rows prove,
        // keep what they cannot.
        val game = game("m1").copy(whitePlayerScore = 3, blackPlayerScore = 0)

        given(gameRepository.findMiscountedSeriesScore(GameStatus.FINISHED)).willReturn(listOf("m1"))
        given(gameRepository.findById("m1")).willReturn(java.util.Optional.of(game))
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc("m1")).willReturn(
            listOf(
                round(game, 1, GameStatus.RESIGN, GameSide.WHITE),
                round(game, 2, GameStatus.FINISH, GameSide.BLACK),
            ),
        )

        runner.run(DefaultApplicationArguments())

        verify(gameRepository).updateSeriesScore("m1", white = 3, black = 1)
    }

    @Test
    fun `nothing to fix writes nothing`() {
        given(gameRepository.findMiscountedSeriesScore(GameStatus.FINISHED)).willReturn(emptyList())

        runner.run(DefaultApplicationArguments())

        verify(
            gameRepository,
            never(),
        ).updateSeriesScore(anyString(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt())
        verify(gamesCache, never()).evict(anyString())
    }
}
