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
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal

/**
 * The game-duration backfill plans one row per terminal game with no duration
 * — the engaged play time its stored moves add up to — and applying the plan
 * writes exactly that, through the targeted update.
 */
class GameDurationBackfillTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val backfill = GameDurationBackfill(gameRepository)

    private fun game(
        id: String,
        moveTimes: List<Long>,
    ): Game {
        val game =
            Game(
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
                        creator = mock(User::class.java),
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.UNLIMITED,
                status = GameStatus.RESIGN,
            )

        return game.copy(
            allMoves =
                moveTimes.mapIndexed { index, time ->
                    GameMove(
                        gameId = id,
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = "e2",
                        toSquare = "e4",
                        piece = 'P',
                        uci = "e2e4",
                        side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                        time = time,
                        whitePlayerTime = 0,
                        blackPlayerTime = 0,
                    )
                },
        )
    }

    @Test
    fun `a game with no duration is planned the time its moves add up to`() {
        val game = game("g1", listOf(1_000L, 4_000L, 9_000L))

        given(gameRepository.findMissingDuration(GameStatus.ENDED)).willReturn(listOf(game))

        val plan = backfill.plan()

        assertThat(plan.examined).isEqualTo(1)
        assertThat(plan.changes).containsExactly(
            Change("g1", mapOf("durationMs" to null), mapOf("durationMs" to GameDuration.engagedDurationMs(game.allMoves))),
        )
        assertThat(GameDuration.engagedDurationMs(game.allMoves)).isEqualTo(8_000L)
        verify(gameRepository, never()).updateDurationMs(anyString(), anyLong())
    }

    @Test
    fun `applying the plan writes the planned duration and nothing else`() {
        val plan = Plan(listOf(Change("g1", mapOf("durationMs" to null), mapOf("durationMs" to 8_000L))), 1)

        val applied = backfill.apply(plan)

        assertThat(applied).isEqualTo(plan.changes)
        verify(gameRepository).updateDurationMs("g1", 8_000L)
    }

    @Test
    fun `every game already timed plans nothing`() {
        given(gameRepository.findMissingDuration(GameStatus.ENDED)).willReturn(emptyList())

        assertThat(backfill.plan()).isEqualTo(Plan.NOTHING)
    }
}
