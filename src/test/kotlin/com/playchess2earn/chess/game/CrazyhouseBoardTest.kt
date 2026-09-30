package com.playchess2earn.chess.game

import com.playchess2earn.scalachesswrapper.LichessGame
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * What the move path takes from scalachess about crazyhouse, pinned where a
 * wrapper or engine upgrade would change it under us.
 *
 * `persistMove` ends a round on the board's own verdict — checkmate,
 * stalemate, automatic draw — and has no crazyhouse branch of its own: a
 * side whose only legal moves are drops must not be called stalemated, or
 * the round would be drawn with a move still to play. The wrapper's move
 * lists (`legalMovesUci`, `legalMoves`) leave drops out, so nothing may
 * decide "no moves left" from them.
 */
class CrazyhouseBoardTest {
    @Test
    fun `a side left with only drops is not stalemated`() {
        // The queen boxes black's king in and black holds a pawn: dropping it
        // is black's only move. The same board without the hand is stalemate.
        val crazyhouse = LichessGame.create("crazyhouse", "k7/8/1Q6/8/8/8/8/7K/p b - - 0 1")
        val standard = LichessGame.create("standard", "k7/8/1Q6/8/8/8/8/7K b - - 0 1")

        assertThat(standard.isStaleMate).isTrue()
        assertThat(crazyhouse.isStaleMate).isFalse()
        assertThat(crazyhouse.isEnd).isFalse()
        assertThat(crazyhouse.isAutoDraw).isFalse()
    }
}
