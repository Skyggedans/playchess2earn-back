package com.playchess2earn.chess.game

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock


class GameDurationTest {
    private val cap = GameDuration.PER_MOVE_CAP_MS
    private val gameStub: Game = mock(Game::class.java)

    private fun move(number: Int, time: Long, round: Int = 1): GameMove =
        GameMove(
            gameId = "g",
            roundNumber = round,
            number = number,
            game = gameStub,
            fromSquare = "e2",
            toSquare = "e4",
            piece = 'P',
            side = GameSide.WHITE,
            time = time,
            whitePlayerTime = 0,
            blackPlayerTime = 0,
            uci = "e2e4",
        )

    @Test
    fun sumsFastMoveDeltasExactly() {
        // Deltas 1s, 2s, 3s — all well below the cap, so counted exactly.
        val moves = listOf(
            move(1, 0),
            move(2, 1_000),
            move(3, 3_000),
            move(4, 6_000),
        )

        assertThat(GameDuration.engagedDurationMs(moves)).isEqualTo(6_000)
    }

    @Test
    fun clampsAOverlongGap() {
        // A 10-minute think is clamped to the 5-minute cap; the fast deltas stay.
        val moves = listOf(
            move(1, 0),
            move(2, 1_000),
            move(3, 1_000 + 10 * 60 * 1_000),
            move(4, 1_000 + 10 * 60 * 1_000 + 2_000),
        )

        assertThat(GameDuration.engagedDurationMs(moves)).isEqualTo(1_000 + cap + 2_000)
    }

    @Test
    fun unlimitedGameEachIdleGapIsCapped() {
        // Correspondence-style: multi-hour gaps between moves — each capped, no
        // dependency on the time control (the function never sees timeLimit).
        val hour = 60L * 60L * 1_000L
        val moves = listOf(
            move(1, 0),
            move(2, 8 * hour),
            move(3, 16 * hour),
        )

        assertThat(GameDuration.engagedDurationMs(moves)).isEqualTo(2 * cap)
    }

    @Test
    fun sumsAcrossRematchRoundsWithCappedInterRoundGap() {
        // Rounds are sorted by (roundNumber, number); the long gap before the
        // rematch's first move is capped like any other.
        val moves = listOf(
            move(1, 1_000 + cap + 500, round = 2),
            move(2, 0, round = 1),
            move(1, 0, round = 1),
            move(2, 1_000 + cap + 1_000, round = 2),
        )

        // round1: 0 -> 0 (delta 0); inter-round gap capped; round2 delta 500.
        assertThat(GameDuration.engagedDurationMs(moves)).isEqualTo(cap + 500)
    }

    @Test
    fun outOfOrderTimestampsNeverGoNegative() {
        val moves = listOf(
            move(1, 5_000),
            move(2, 1_000),
            move(3, 4_000),
        )

        // delta1 = max(0, 1000-5000) = 0; delta2 = 3000.
        assertThat(GameDuration.engagedDurationMs(moves)).isEqualTo(3_000)
    }

    @Test
    fun zeroOrOneMoveIsZero() {
        assertThat(GameDuration.engagedDurationMs(emptyList())).isEqualTo(0)
        assertThat(GameDuration.engagedDurationMs(listOf(move(1, 1_234)))).isEqualTo(0)
    }
}
