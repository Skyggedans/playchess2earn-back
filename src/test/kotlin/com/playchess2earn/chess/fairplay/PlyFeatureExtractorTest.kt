package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.analysis.GameMoveAnalysis
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

class PlyFeatureExtractorTest {
    private val extractor = PlyFeatureExtractor(object : LichessMapper() {})
    private val gameStub: Game = mock(Game::class.java)

    /** A Ruy Lopez opening, plus the clock ticking down a second a move. */
    private val ucis = listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "a7a6", "b5c6", "d7c6")

    private fun moves(
        ucis: List<String> = this.ucis,
        times: List<Long> = ucis.indices.map { 1_000L + it * 1_000L },
        clocks: List<Int> = ucis.indices.map { 180_000 - it * 1_000 },
    ) = ucis.mapIndexed { index, uci ->
        // A drop (`P@e3`) is stored as the move channel stores it: no square
        // it came from, the square it went to.
        val isDrop = uci[1] == '@'

        GameMove(
            gameId = "g",
            roundNumber = 1,
            number = index + 1,
            game = gameStub,
            fromSquare = if (isDrop) null else uci.substring(0, 2),
            toSquare = if (isDrop) uci.substring(2) else uci.substring(2, 4),
            piece = 'P',
            isDrop = if (isDrop) true else null,
            side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
            time = times[index],
            whitePlayerTime = clocks[index],
            blackPlayerTime = clocks[index],
            uci = uci,
        )
    }

    private fun analyses(
        count: Int = ucis.size,
        cp: (Int) -> Int? = { 20 },
        bestMove: (Int) -> String? = { "e2e4" },
    ) = (1..count).map { ply ->
        GameMoveAnalysis(
            ply = ply,
            side = if (ply % 2 == 1) "white" else "black",
            uci = ucis.getOrNull(ply - 1),
            cp = cp(ply),
            bestMove = if (ply == 1) null else bestMove(ply),
            cpLoss = 15,
        )
    }

    private fun extract(
        moves: List<GameMove> = moves(),
        analyses: List<GameMoveAnalysis> = analyses(),
        timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
        variant: GameVariant = GameVariant.CLASSIC,
    ) = extractor.extract(variant, timeLimit, moves, analyses)

    @Test
    fun `one feature row per ply, in order`() {
        val features = extract()!!

        assertThat(features).hasSize(ucis.size)
        assertThat(features.map { it.ply }).isEqualTo((1..ucis.size).toList())
    }

    @Test
    fun `the first ply is never scorable`() {
        // The engine never evaluates the start position, so there is no best move
        // to have agreed with and its reported loss is measured from a constant.
        val first = extract()!!.first()

        assertThat(first.bestUci).isNull()
        assertThat(first.cpBefore).isNull()
        assertThat(first.cpLoss).isNull()
        assertThat(first.isUsable).isFalse()
    }

    @Test
    fun `think time is the gap between server timestamps, and not before the clock starts`() {
        // The clock does not decrement until both sides have moved.
        val features = extract(moves = moves(times = listOf(0, 5_000, 9_000, 30_000, 31_000, 32_000, 33_000, 34_000)))!!

        assertThat(features[0].thinkMs).isNull()
        assertThat(features[1].thinkMs).isNull()
        assertThat(features[2].thinkMs).isEqualTo(4_000)
        assertThat(features[3].thinkMs).isEqualTo(21_000)
    }

    @Test
    fun `an out-of-order timestamp never becomes negative time`() {
        val features = extract(moves = moves(times = listOf(0, 1_000, 9_000, 2_000, 3_000, 4_000, 5_000, 6_000)))!!

        assertThat(features[3].thinkMs).isEqualTo(0)
    }

    @Test
    fun `a ply the engine could not evaluate is not scorable`() {
        // A per-position timeout is written into the response as an empty
        // evaluation, and it corrupts the neighbouring loss too.
        val features = extract(analyses = analyses(cp = { ply -> if (ply == 5) null else 20 }))!!

        assertThat(features[4].isUsable).isFalse()
        assertThat(features[4].cpLoss).isNull()
        assertThat(features[5].isUsable).isTrue()
    }

    @Test
    fun `the position before a ply is the previous ply's evaluation`() {
        val features = extract(analyses = analyses(cp = { ply -> ply * 10 }))!!

        assertThat(features[3].cpBefore).isEqualTo(30)
        assertThat(features[3].cpAfter).isEqualTo(40)
    }

    @Test
    fun `a capture is seen, and the only recapture is marked as forced`() {
        // 7. Bxc6 dxc6 — the recapture is the tell a cheater pauses on, and it
        // must never be credited as a hard move.
        val features = extract()!!

        assertThat(features[6].isCapture).isTrue()
        assertThat(features[7].isCapture).isTrue()
        assertThat(features[7].isSoleRecapture).isFalse()
    }

    @Test
    fun `an unlimited game reports no clock at all`() {
        // Both clock columns sit at their starting value forever there; reading
        // them would invent time pressure that never existed.
        val features = extract(timeLimit = GameTimeLimit.UNLIMITED)!!

        assertThat(features.map { it.clockRemainingMs }).containsOnlyNulls()
    }

    @Test
    fun `a clocked game reports the mover's own clock`() {
        val features = extract()!!

        assertThat(features[2].clockRemainingMs).isEqualTo(178_000)
    }

    @Test
    fun `an unplayable move gives up instead of throwing`() {
        val broken = moves(ucis = listOf("e2e4", "e2e4"))

        assertThat(extract(moves = broken, analyses = analyses(count = 2))).isNull()
    }

    @Test
    fun `a crazyhouse round is described ply by ply, its drops included`() {
        // e4 d5 exd5 Qxd5, then each side puts the pawn it took back on the
        // board. A drop captures nothing, whatever square it lands on.
        val drops = listOf("e2e4", "d7d5", "e4d5", "d8d5", "P@e3", "P@e4")

        val features =
            extract(
                moves = moves(ucis = drops),
                analyses = analyses(count = drops.size),
                variant = GameVariant.CRAZY_HOUSE,
            )!!

        assertThat(features.map { it.ply }).isEqualTo((1..drops.size).toList())
        assertThat(features.map { it.isCapture }).containsExactly(false, false, true, true, false, false)
    }

    @Test
    fun `a crazyhouse ply counts the drops among its legal moves`() {
        // After 1.e4 d5 2.exd5 Qxd5 white has 29 moves on the board and a pawn
        // for any of 33 squares; after 3.P@e3 black has 47 and 32 (dartchess's
        // counts). Without the drops a ply with one board move and a hand full
        // of drops would read as forced.
        val drops = listOf("e2e4", "d7d5", "e4d5", "d8d5", "P@e3", "P@e4")

        val features =
            extract(
                moves = moves(ucis = drops),
                analyses = analyses(count = drops.size),
                variant = GameVariant.CRAZY_HOUSE,
            )!!

        assertThat(features[4].legalMoves).isEqualTo(29 + 33)
        assertThat(features[5].legalMoves).isEqualTo(47 + 32)
    }

    @Test
    fun `a round with no moves has nothing to describe`() {
        assertThat(extract(moves = emptyList(), analyses = emptyList())).isNull()
    }

    @Test
    fun `every ply records how many legal moves there were`() {
        val features = extract()!!

        // Twenty from the start position, and never zero on a legal game.
        assertThat(features.first().legalMoves).isEqualTo(20)
        assertThat(features.map { it.legalMoves }).allMatch { it > 0 }
    }
}
