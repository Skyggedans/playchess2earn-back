package com.playchess2earn.chess.bot

import com.playchess2earn.chess.analysis.AnalysisEngineClient
import com.playchess2earn.chess.analysis.AnalyzePositionRequest
import com.playchess2earn.chess.analysis.AnalyzePositionResponse
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.scalachesswrapper.LichessGame
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import kotlin.random.Random

/**
 * Where a bot's move comes from (EG-882): the pooled engine, weakened to the
 * level's skill and depth, and checked against the board before it is
 * played. The game must never stall on the engine — an error, a timeout, a
 * move the board refuses or no move at all fall back to a random legal move.
 */
class BotEngineTest {
    private val client = mock(AnalysisEngineClient::class.java)
    private val engine = BotEngine(client, object : LichessMapper() {}, Random(11))

    @ParameterizedTest
    @EnumSource(BotLevel::class)
    fun `the engine is asked at the level's strength, depth and time`(level: BotLevel) {
        answer("e2e4")

        val move = engine.chooseMove(START, GameVariant.CLASSIC, level)

        assertThat(move).isEqualTo(BotMove(from = "e2", to = "e4", uci = "e2e4", promotion = null))

        val request = ArgumentCaptor.forClass(AnalyzePositionRequest::class.java)
        verify(client).analyze(nn(request.capture()))

        assertThat(request.value.fen).isEqualTo(START)
        assertThat(request.value.variant).isEqualTo("chess")
        assertThat(request.value.skillLevel).isEqualTo(level.skillLevel)
        assertThat(request.value.depth).isEqualTo(level.depth)
        assertThat(request.value.moveTimeMs).isEqualTo(level.moveTimeMs)
    }

    @Test
    fun `the levels get stronger in order`() {
        assertThat(BotLevel.entries.map { it.skillLevel }).isSorted()
        assertThat(BotLevel.entries.map { it.rating }).containsExactly(1000, 1500, 2000)
        assertThat(BotLevel.entries.map { it.nickname }).containsExactly("bot_rookie", "bot_knight", "bot_master")
    }

    @Test
    fun `an antichess position is asked as antichess`() {
        answer("e2e3")

        engine.chooseMove(ANTICHESS_START, GameVariant.ANTICHESS, BotLevel.EASY)

        val request = ArgumentCaptor.forClass(AnalyzePositionRequest::class.java)
        verify(client).analyze(nn(request.capture()))

        assertThat(request.value.variant).isEqualTo("antichess")
    }

    @Test
    fun `a promotion is played with its piece`() {
        answer("a7a8q")

        assertThat(engine.chooseMove(PROMOTION, GameVariant.CLASSIC, BotLevel.HARD))
            .isEqualTo(BotMove(from = "a7", to = "a8", uci = "a7a8q", promotion = 'q'))
    }

    @Test
    fun `the engine's castle is played as one the board accepts`() {
        answer("e1g1")

        val move = engine.chooseMove(CASTLE, GameVariant.CLASSIC, BotLevel.HARD)

        assertThat(move.from).isEqualTo("e1")
        assertThat(isLegal(CASTLE, move)).isTrue()
        assertThat(move.to).isIn("g1", "h1")
    }

    @Test
    fun `an engine that fails gives way to a random legal move`() {
        given(client.analyze(nn(any()))).willThrow(IllegalStateException("engine pool exhausted"))

        val move = engine.chooseMove(START, GameVariant.CLASSIC, BotLevel.MEDIUM)

        assertThat(isLegal(START, move)).isTrue()
    }

    @Test
    fun `an engine move the board refuses, or none at all, gives way to a random legal move`() {
        answer("e2e5")
        assertThat(isLegal(START, engine.chooseMove(START, GameVariant.CLASSIC, BotLevel.MEDIUM))).isTrue()

        answer(null)
        assertThat(isLegal(START, engine.chooseMove(START, GameVariant.CLASSIC, BotLevel.MEDIUM))).isTrue()
    }

    private fun answer(bestMove: String?) {
        given(client.analyze(nn(any()))).willReturn(AnalyzePositionResponse(bestMove = bestMove))
    }

    private fun isLegal(
        fen: String,
        move: BotMove,
    ): Boolean {
        val board = LichessGame.create("standard", fen)
        val from = LichessGame.getSquareFromKey(move.from).asInt
        val to = LichessGame.getSquareFromKey(move.to).asInt

        return move.promotion?.let { board.isMoveLegal(from, to, it) } ?: board.isMoveLegal(from, to)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        const val ANTICHESS_START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w - - 0 1"
        const val PROMOTION = "7k/P7/8/8/8/8/8/K7 w - - 0 1"
        const val CASTLE = "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1"
    }
}
