package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.chess.GameVariant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The engine's UCI line read back as SAN on the round's own board (EG-794),
 * and null — so the caller falls back to labelled UCI — whenever the board
 * will not play it.
 */
class EngineLineSanTest {
    private val lines = EngineLineSan(object : LichessMapper() {})
    private val start = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    @Test
    fun `a line from the start position reads as SAN`() {
        assertThat(lines.toSan(GameVariant.CLASSIC, start, listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5")))
            .containsExactly("e4", "e5", "Nf3", "Nc6", "Bb5")
    }

    @Test
    fun `a promotion keeps its piece`() {
        val fen = "8/4P1k1/8/8/8/8/6K1/8 w - - 0 1"

        assertThat(lines.toSan(GameVariant.CLASSIC, fen, listOf("e7e8q"))).containsExactly("e8=Q")
    }

    @Test
    fun `an antichess capture is read on the antichess board`() {
        val fen = "rnbqkbnr/pppp1ppp/8/4p3/3P4/8/PPP1PPPP/RNBQKBNR w - - 0 2"

        assertThat(lines.toSan(GameVariant.ANTICHESS, fen, listOf("d4e5"))).containsExactly("dxe5")
    }

    @Test
    fun `a crazyhouse drop reads with its at sign`() {
        val fen = "rnbqkbnr/ppp1pppp/8/8/8/8/PPPP1PPP/RNBQKBNR/Pp w KQkq - 0 3"

        assertThat(lines.toSan(GameVariant.CRAZY_HOUSE, fen, listOf("P@e4"))).containsExactly("P@e4")
    }

    @Test
    fun `a line the board refuses is no line`() {
        assertThat(lines.toSan(GameVariant.CLASSIC, start, listOf("e2e5"))).isNull()
        assertThat(lines.toSan(GameVariant.CLASSIC, start, listOf("zz"))).isNull()
    }

    @Test
    fun `a chess960 round has no start position of the variant's own`() {
        assertThat(lines.startFen(GameVariant.CHESS_960)).isNull()
        assertThat(lines.startFen(GameVariant.CLASSIC)).startsWith("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w")
    }
}
