package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.event.AnalyzeGameEvent
import com.playchess2earn.chess.shared.replica.Replica
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional

/**
 * The engine's best line in the position before each move, kept beside the best
 * move so the analysis can show the idea behind it, not only its first ply
 * (EG-773). It rides in the stored moves JSON, so a round analysed before the
 * line existed reads with none.
 */
class GameAnalysisPvTest {
    private val repository = mock(GameAnalysisRepository::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val objectMapper = jacksonObjectMapper()
    private val now: Instant = Instant.parse("2026-11-18T12:00:00Z")
    private val claim = AnalysisClaim(by = "replica-a", at = now)

    private fun service(): GameAnalysisService =
        GameAnalysisService(
            client = mock(AnalysisEngineClient::class.java),
            fenReplay = FenReplay(object : LichessMapper() {}),
            gameAnalysisRepository = repository,
            gameRepository = gameRepository,
            objectMapper = objectMapper,
            positionEvaluationRepository = mock(PositionEvaluationRepository::class.java),
            properties = AnalysisProperties(enabled = true),
            autoProperties = AnalysisAutoProperties(),
            antiCheat = AntiCheatProperties(),
            eventPublisher = { },
            analysisExecutor = mock(ThreadPoolTaskExecutor::class.java),
            replica = mock(Replica::class.java).also { given(it.id).willReturn("replica-a") },
            clock = Clock.fixed(now, ZoneOffset.UTC),
            self = mock(GameAnalysisService::class.java),
        )

    private fun finishedGame() {
        val game = mock(Game::class.java)
        given(game.currentRoundNumber).willReturn(1)
        given(game.status).willReturn(GameStatus.FINISH)
        given(gameRepository.findById("g1")).willReturn(Optional.of(game))
    }

    @Test
    fun `the engine's answer carries each move's line`() {
        val response =
            objectMapper.readValue<AnalyzeGameResponse>(
                """
                {"engine": "fairy-stockfish", "moveTimeMs": 500, "moves": [
                  {"ply": 1, "side": "white", "uci": "e2e4", "cpLoss": 0},
                  {"ply": 2, "side": "black", "uci": "f7f6", "bestMove": "e7e5",
                   "pv": ["e7e5", "g1f3", "b8c6"], "cpLoss": 120, "judgment": "mistake"}
                ]}
                """.trimIndent(),
            )

        assertThat(response.moves[0].pv).isNull()
        assertThat(response.moves[1].pv).containsExactly("e7e5", "g1f3", "b8c6")
    }

    @Test
    fun `a stored line is what the client reads for the move`() {
        val row =
            GameAnalysis(
                gameId = "g1",
                roundNumber = 1,
                status = GameAnalysisStatus.RUNNING,
                claimedAt = claim.at,
                claimedBy = claim.by,
            )

        given(repository.lockById("g1", 1)).willReturn(row)
        given(repository.findById(GameAnalysisId("g1", 1))).willReturn(Optional.of(row))
        finishedGame()

        service().store(
            AnalyzeGameEvent("g1", 1),
            claim,
            AnalyzeGameResponse(
                engine = "fairy-stockfish",
                moves =
                    listOf(
                        GameMoveAnalysis(ply = 1, side = "white", uci = "e2e4"),
                        GameMoveAnalysis(
                            ply = 2,
                            side = "black",
                            uci = "f7f6",
                            bestMove = "e7e5",
                            pv = listOf("e7e5", "g1f3", "b8c6"),
                            judgment = "mistake",
                        ),
                    ),
            ),
            listOf("fen-1", "fen-2"),
        )

        val moves = service().getAnalysis("g1", 1).moves

        assertThat(moves[0].pv).isNull()
        assertThat(moves[1].pv).containsExactly("e7e5", "g1f3", "b8c6")
        assertThat(objectMapper.writeValueAsString(moves[1])).contains("\"pv\":[\"e7e5\",\"g1f3\",\"b8c6\"]")
    }

    @Test
    fun `a round analysed before lines were kept reads with none`() {
        val row =
            GameAnalysis(
                gameId = "g1",
                roundNumber = 1,
                status = GameAnalysisStatus.READY,
            ).apply {
                movesJson = """[{"ply":1,"side":"white","uci":"e2e4","bestMove":"d2d4","cpLoss":40,"judgment":"inaccuracy"}]"""
            }

        given(repository.findById(GameAnalysisId("g1", 1))).willReturn(Optional.of(row))
        finishedGame()

        val moves = service().getAnalysis("g1", 1).moves

        assertThat(moves.single().bestMove).isEqualTo("d2d4")
        assertThat(moves.single().pv).isNull()
    }
}
