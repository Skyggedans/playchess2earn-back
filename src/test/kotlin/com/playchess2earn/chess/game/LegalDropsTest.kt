package com.playchess2earn.chess.game

import com.playchess2earn.scalachesswrapper.LichessGame
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * How many drops the side to move may play — the half of a crazyhouse
 * position the wrapper's move list leaves out. Each count was taken from
 * dartchess, an implementation of the rules that shares no code with
 * scalachess.
 */
class LegalDropsTest {
    private fun crazyhouse(fen: String) = LichessGame.create("crazyhouse", fen)

    @Test
    fun `a side with only drops to play has every one of them`() {
        // The queen on b3 takes every square from white's king, which is not in
        // check: the pawn may go anywhere on ranks 2 to 7 but b3.
        val game = crazyhouse("7k/8/8/8/8/1q6/8/K7/P w - - 0 30")

        assertThat(game.legalMovesUci).isEmpty()
        assertThat(game.legalDropCount("crazyhouse")).isEqualTo(47)
    }

    @Test
    fun `out of check every piece in hand may go to every empty square, a pawn kept off the back ranks`() {
        // 62 empty squares for the knight; the pawn loses rank 1 and rank 8.
        val game = crazyhouse("7k/8/8/8/8/8/8/4K3/PN w - - 0 1")

        assertThat(game.legalDropCount("crazyhouse")).isEqualTo(110)
    }

    @Test
    fun `in check only a drop that blocks it counts`() {
        // The rook on e8 checks down the e-file: e2 to e7 are the blocks.
        assertThat(crazyhouse("4r2k/8/8/8/8/8/8/4K3/N w - - 0 1").legalDropCount("crazyhouse")).isEqualTo(6)
        assertThat(crazyhouse("4r2k/8/8/8/8/8/8/4K3/P w - - 0 1").legalDropCount("crazyhouse")).isEqualTo(6)
    }

    @Test
    fun `a knight's check cannot be blocked by a drop`() {
        val game = crazyhouse("7k/8/8/8/8/5n2/8/4K3/Q w - - 0 1")

        assertThat(game.legalDropCount("crazyhouse")).isZero()
    }

    @Test
    fun `only the mover's own hand counts`() {
        // Black holds the pawn; white, to move, holds nothing.
        val game = crazyhouse("7k/8/8/8/8/8/8/4K3/p w - - 0 1")

        assertThat(game.legalDropCount("crazyhouse")).isZero()
    }

    @Test
    fun `a board with nothing in hand, or no hands at all, has no drops`() {
        assertThat(LichessGame.create("crazyhouse").legalDropCount("crazyhouse")).isZero()
        assertThat(LichessGame.create("standard").legalDropCount("standard")).isZero()
    }
}
