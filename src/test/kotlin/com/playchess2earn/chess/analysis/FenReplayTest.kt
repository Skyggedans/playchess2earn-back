package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.scalachesswrapper.LichessGame
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/**
 * Replay is checked against the same engine reached through the other door:
 * [FenReplay] walks the moves by UCI square pair, the expectations are built by
 * feeding SAN text to `LichessGame.create`. Two independent parsers agreeing on
 * every intermediate position is the property that matters — these FENs stand in
 * for ones the live evaluator would otherwise have stored.
 */
class FenReplayTest {
    private val mapper = object : LichessMapper() {}
    private val replay = FenReplay(mapper)
    private val gameStub: Game = mock(Game::class.java)

    private fun moves(ucis: List<String>): List<GameMove> =
        ucis.mapIndexed { index, uci ->
            GameMove(
                gameId = "g",
                roundNumber = 1,
                number = index + 1,
                game = gameStub,
                fromSquare = uci.substring(0, 2),
                toSquare = uci.substring(2, 4),
                piece = 'P',
                side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                time = index.toLong(),
                whitePlayerTime = 0,
                blackPlayerTime = 0,
                uci = uci,
            )
        }

    /** The FEN after each SAN prefix, straight from the engine. */
    private fun expectedFens(sans: List<String>): List<String> = sans.indices.map { LichessGame.create("standard", sans.take(it + 1)).fen }

    @Test
    fun `every ply position matches the same game built from its move text`() {
        val sans = listOf("e4", "e5", "Nf3", "Nc6", "Bb5", "a6")
        val ucis = listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "a7a6")

        val fens = replay.fensAfterEachPly(GameVariant.CLASSIC, moves(ucis))

        assertThat(fens).isEqualTo(expectedFens(sans))
    }

    @Test
    fun `a promotion is read off the fifth character of the uci`() {
        // The move row has no promotion column — the uci is the only record of it,
        // so a queen appearing on h8 is the whole point of this case.
        val sans = listOf("h4", "g5", "hxg5", "h6", "gxh6", "Nf6", "h7", "Rg8", "h8=Q")
        val ucis = listOf("h2h4", "g7g5", "h4g5", "h7h6", "g5h6", "g8f6", "h6h7", "h8g8", "h7h8q")

        val fens = replay.fensAfterEachPly(GameVariant.CLASSIC, moves(ucis))

        assertThat(fens).isEqualTo(expectedFens(sans))
        assertThat(fens?.last()).startsWith("rnbqkbrQ/")
    }

    @Test
    fun `an unplayable move gives up instead of throwing`() {
        // The caller treats null as "fall back to the stored positions"; an
        // exception escaping here would fail the whole round instead.
        val fens = replay.fensAfterEachPly(GameVariant.CLASSIC, moves(listOf("e2e4", "e2e4")))

        assertThat(fens).isNull()
    }

    @Test
    fun `an unparseable square gives up instead of throwing`() {
        val fens = replay.fensAfterEachPly(GameVariant.CLASSIC, moves(listOf("z9z9")))

        assertThat(fens).isNull()
    }

    @Test
    fun `a round with no moves has nothing to replay`() {
        assertThat(replay.fensAfterEachPly(GameVariant.CLASSIC, emptyList())).isNull()
    }
}
