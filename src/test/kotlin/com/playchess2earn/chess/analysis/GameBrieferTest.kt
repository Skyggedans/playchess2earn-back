package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.game.GameConclusionReason
import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.chess.GameVariant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * What the recap and the coach are told about a round (EG-794).
 *
 * The Gemini prompt named no variant and dropped the engine's best move and
 * line, so every recap was a generic standard-chess one and an Antichess game
 * came back as a "forced mate". The block now carries the variant and its
 * objective, how the game ended, and for each inaccuracy, mistake and blunder
 * the move the engine preferred with its line, in SAN.
 */
class GameBrieferTest {
    private val briefer = CoachFakes.briefer()

    @Test
    fun `a mistake carries the engine's better move and line in SAN`() {
        val brief = briefer.brief(CoachFakes.game(), null, CoachFakes.analysis(CoachFakes.e4f6))

        assertThat(brief)
            .contains("1. e4 (White, alice) — eval +0.30")
            .contains("1... f6 (Black, bob) — eval +1.20 — MISTAKE, losing 90 centipawns.")
            .contains("Engine's better move: e5; engine line: e5 Nf3.")
    }

    @Test
    fun `a sound move carries no engine line`() {
        val brief = briefer.brief(CoachFakes.game(), null, CoachFakes.analysis(CoachFakes.e4f6))

        assertThat(brief.lines().single { it.startsWith("1. e4") }).doesNotContain("Engine")
    }

    @Test
    fun `a line the board cannot replay is given in UCI and labelled so`() {
        val moves = listOf(CoachFakes.e4f6[0], CoachFakes.e4f6[1].copy(pv = listOf("e7e5", "a1a8")))

        val brief = briefer.brief(CoachFakes.game(), null, CoachFakes.analysis(moves))

        assertThat(brief).contains("Engine's better move (UCI): e7e5; engine line (UCI): e7e5 a1a8.")
    }

    @Test
    fun `the first move's line is replayed from the variant's start position`() {
        val moves =
            listOf(
                GameMoveAnalysis(
                    ply = 1,
                    side = "white",
                    san = "g4",
                    uci = "g2g4",
                    cp = -250,
                    bestMove = "e2e3",
                    pv = listOf("e2e3", "b7b5"),
                    cpLoss = 260,
                    judgment = "blunder",
                ),
            )

        val brief = briefer.brief(CoachFakes.game(variant = GameVariant.ANTICHESS), null, CoachFakes.analysis(moves))

        assertThat(brief).contains("BLUNDER").contains("Engine's better move: e3; engine line: e3 b5.")
    }

    @Test
    fun `an antichess game is told by its own objective, and its win is no checkmate`() {
        val brief =
            briefer.brief(
                CoachFakes.game(variant = GameVariant.ANTICHESS, winner = GameSide.BLACK),
                null,
                CoachFakes.analysis(CoachFakes.e4f6),
            )

        assertThat(brief)
            .contains("Variant: Antichess")
            .contains("wins by losing all of their pieces")
            .contains("Captures are compulsory")
            .contains("there is no check and no checkmate")
            .contains("Result: bob (Black) won.")
            .contains("do not call it a checkmate")
    }

    @Test
    fun `every variant is named with an objective of its own`() {
        val objectives = GameVariant.entries.map { VariantObjective.rulesOf(it) }

        assertThat(objectives).doesNotHaveDuplicates().allSatisfy { assertThat(it).isNotBlank() }
        assertThat(GameVariant.entries.map { VariantObjective.nameOf(it) }).doesNotHaveDuplicates()
    }

    @Test
    fun `a standard checkmate is called one, and other endings by their rule`() {
        assertThat(briefer.brief(CoachFakes.game(), null, CoachFakes.analysis()))
            .contains("How it ended: checkmate.")
        assertThat(briefer.brief(CoachFakes.game(reason = GameConclusionReason.TIMEOUT), null, CoachFakes.analysis()))
            .contains("How it ended: the loser ran out of time.")
        assertThat(
            briefer.brief(
                CoachFakes.game(status = GameStatus.DRAW, winner = null, reason = GameConclusionReason.AGREEMENT),
                null,
                CoachFakes.analysis(),
            ),
        ).contains("Result: Draw.").contains("How it ended: the players agreed a draw.")
    }

    @Test
    fun `a forced win is told without the word mate`() {
        val moves = listOf(CoachFakes.e4f6[0].copy(cp = null, mate = 3), CoachFakes.e4f6[1].copy(cp = null, mate = -2))

        val brief = briefer.brief(CoachFakes.game(variant = GameVariant.ANTICHESS), null, CoachFakes.analysis(moves))

        assertThat(brief).contains("eval White forces a win in 3").contains("eval Black forces a win in 2")
    }

    @Test
    fun `a past round is told with the players who sat in it and its own result`() {
        // The series is on round 2, the rematch swapped the colours (EG-501)
        // and nobody has won it yet; round 1 was alice's, as white, on time.
        val game = CoachFakes.game(white = "bob", black = "alice", winner = null, reason = null, currentRound = 2)
        val round =
            GameRound(game = game, number = 1, status = GameStatus.TIMEOUT).also {
                it.winnerSide = GameSide.WHITE
                it.whitePlayerNickname = "alice"
                it.blackPlayerNickname = "bob"
                it.conclusionReason = GameConclusionReason.TIMEOUT
            }

        val brief = briefer.brief(game, round, CoachFakes.analysis())

        assertThat(brief)
            .contains("White: alice. Black: bob.")
            .contains("Result: alice (White) won.")
            .contains("How it ended: the loser ran out of time.")
    }

    @Test
    fun `the same round is briefed byte for byte the same, so the cache holds`() {
        val first = briefer.brief(CoachFakes.game(), null, CoachFakes.analysis(CoachFakes.e4f6))
        val second = briefer.brief(CoachFakes.game(), null, CoachFakes.analysis(CoachFakes.e4f6))

        assertThat(first).isEqualTo(second).startsWith("<game>").endsWith("</game>")
    }
}
