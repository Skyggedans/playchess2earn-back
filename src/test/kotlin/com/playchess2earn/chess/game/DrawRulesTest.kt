package com.playchess2earn.chess.game

import com.playchess2earn.scalachesswrapper.LichessGame
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Pins what the engine actually reports, because the names lie.
 *
 * `LichessGame.isInsufficientMaterial` is scalachess's
 * `opponentHasInsufficientMaterial` — the predicate for "can this side still
 * mate if their opponent flags", not "is this position dead". It is true of a
 * lone king facing a king and rook, which is a won endgame, not a draw. The
 * move handler used it to declare draws, so every K+R endgame was drawn the
 * moment the losing side moved and both stakes went back.
 *
 * These are the observations `GameService.autoDrawReason` is built on. If a
 * scalachess bump changes any of them, the classification is wrong and this
 * fails rather than the result screen quietly renaming endings.
 */
class DrawRulesTest {
    private fun at(fen: String) = LichessGame.create("standard", fen)

    @Test
    fun `a king and rook against a lone king is not a draw`() {
        val position = at("8/8/4k3/8/8/4K3/4R3/8 w - - 4 40")

        assertThat(position.isAutoDraw).isFalse()
        // The trap: the predicate that used to decide draws says yes here.
        assertThat(position.isInsufficientMaterial).isTrue()
    }

    @Test
    fun `bare kings and a lone knight are dead positions`() {
        assertThat(at("8/8/4k3/8/8/4K3/8/8 w - - 4 40").isAutoDraw).isTrue()
        assertThat(at("8/8/4k3/8/8/4K3/4N3/8 w - - 4 40").isAutoDraw).isTrue()
    }

    @Test
    fun `a halfmove clock at a hundred draws automatically`() {
        assertThat(at("8/8/4k3/8/8/4K3/4R3/8 w - - 100 80").isAutoDraw).isTrue()
    }

    @Test
    fun `stalemate is reported on its own and never as an automatic draw`() {
        val position = at("7k/5Q2/6K1/8/8/8/8/8 b - - 4 40")

        assertThat(position.isStaleMate).isTrue()
        // Which is why the move handler needs its own arm for it — relying on
        // autoDraw left a stalemated player with no legal moves and a running clock.
        assertThat(position.isAutoDraw).isFalse()
        assertThat(position.isCheckMate).isFalse()
    }

    @Test
    fun `a threefold repetition does not end the game by itself`() {
        val repeated =
            LichessGame.create(
                "standard",
                listOf("Nf3", "Nf6", "Ng1", "Ng8", "Nf3", "Nf6", "Ng1", "Ng8", "Nf3", "Nf6", "Ng1", "Ng8"),
            )

        // Repetition stays claimable rather than automatic, and the product has
        // no way to claim it — so there is no threefold ending to name.
        assertThat(repeated.isAutoDraw).isFalse()
        assertThat(repeated.isEnd).isFalse()
    }

    @Test
    fun `a fen always carries six fields, so the halfmove clock is readable`() {
        assertThat(LichessGame.create("standard", listOf("e4", "e5")).fen.split(" ")).hasSize(6)
    }
}
