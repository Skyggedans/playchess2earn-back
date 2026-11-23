package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameConclusionReason
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameVariant
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

/** The recap's and the coach's shared fixtures (EG-794). */
object CoachFakes {
    val objectMapper = jacksonObjectMapper()

    fun briefer(): GameBriefer = GameBriefer(objectMapper, EngineLineSan(object : LichessMapper() {}))

    /** A one-round game as its row reads once it is over. */
    fun game(
        variant: GameVariant = GameVariant.CLASSIC,
        status: GameStatus = GameStatus.FINISH,
        white: String = "alice",
        black: String = "bob",
        winner: GameSide? = GameSide.WHITE,
        reason: GameConclusionReason? = GameConclusionReason.CHECKMATE,
        currentRound: Int = 1,
    ): Game {
        val lobby = mock(LobbyGame::class.java)
        val game = mock(Game::class.java)

        given(lobby.variant).willReturn(variant)
        given(game.lobby).willReturn(lobby)
        given(game.status).willReturn(status)
        given(game.currentRoundNumber).willReturn(currentRound)
        given(game.whitePlayerNickname).willReturn(white)
        given(game.blackPlayerNickname).willReturn(black)
        given(game.winnerSide).willReturn(winner)
        given(game.conclusionReason).willReturn(reason)

        return game
    }

    fun analysis(
        moves: List<GameMoveAnalysis> = emptyList(),
        status: GameAnalysisStatus = GameAnalysisStatus.READY,
    ): GameAnalysis =
        GameAnalysis(
            gameId = "g1",
            roundNumber = 1,
            status = status,
            movesJson = objectMapper.writeValueAsString(moves),
            whiteAccuracy = 91.24,
            blackAccuracy = 63.0,
            whiteInaccuracies = 1,
            blackBlunders = 1,
        )

    /** 1. e4 f6? — black's mistake, where the engine wanted 1... e5 2. Nf3. */
    val e4f6: List<GameMoveAnalysis> =
        listOf(
            GameMoveAnalysis(
                ply = 1,
                side = "white",
                san = "e4",
                uci = "e2e4",
                cp = 30,
                bestMove = "e2e4",
                fen = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1",
            ),
            GameMoveAnalysis(
                ply = 2,
                side = "black",
                san = "f6",
                uci = "f7f6",
                cp = 120,
                bestMove = "e7e5",
                pv = listOf("e7e5", "g1f3"),
                cpLoss = 90,
                judgment = "mistake",
                fen = "rnbqkbnr/ppppp1pp/5p2/8/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2",
            ),
        )
}
