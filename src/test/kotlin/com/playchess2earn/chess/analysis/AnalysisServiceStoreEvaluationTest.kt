package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameMapper
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.EvaluatePositionEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.user.User
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.util.Optional

/**
 * Storing an evaluation must not write the game row back from the snapshot it
 * loaded a few milliseconds earlier.
 *
 * It did: `findById` → `copy(evaluation…)` → `save`, which Hibernate turns into
 * an UPDATE of every column from that snapshot. A move, a resignation or a
 * timeout committed in between was silently overwritten — the row said PROGRESS
 * again after a RESIGN — and the stale snapshot was broadcast as the game's
 * state. The evaluation columns are the only thing this path may write.
 */
class AnalysisServiceStoreEvaluationTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val gameMapper = mock(GameMapper::class.java)

    private val service =
        AnalysisService(
            cacheManager = mock(CacheManager::class.java),
            client = mock(AnalysisEngineClient::class.java),
            gameMapper = gameMapper,
            gameRepository = gameRepository,
            positionEvaluationRepository = mock(PositionEvaluationRepository::class.java),
            properties = AnalysisProperties(),
            roundRepository = mock(GameRoundRepository::class.java),
            eventPublisher = eventPublisher,
            self = mock(AnalysisService::class.java),
        )

    private fun <T> nn(value: T?): T = value as T

    private fun game(status: GameStatus = GameStatus.PROGRESS) =
        Game(
            id = "g1",
            lobby =
                LobbyGame(
                    id = "g1",
                    bet = BigDecimal.ZERO,
                    timeLimit = GameTimeLimit.UNLIMITED,
                    variant = GameVariant.CLASSIC,
                    recordable = false,
                    side = GameSideSelection.RANDOM,
                    creatorNickname = "u1",
                    type = GameType.PUBLIC,
                    creator = mock(User::class.java),
                ),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.UNLIMITED,
            status = status,
            currentRoundNumber = 2,
        )

    private val event =
        EvaluatePositionEvent(
            gameId = "g1",
            roundNumber = 2,
            moveNumber = 18,
            fen = "rn2kb1r/ppp1pppp/8/5b2/5P2/3P1qn1/PPP3KP/RNBQ2NR w kq - 0 10",
            variant = GameVariant.CLASSIC,
        )

    private val response = AnalyzePositionResponse(cp = 907, depth = 17, bestMove = "d1f3", engine = "fairy-stockfish")

    @Test
    fun `the evaluation is written on its own, never the whole row`() {
        val fresh = game()

        given(gameRepository.existsById("g1")).willReturn(true)
        given(gameRepository.findById("g1")).willReturn(Optional.of(fresh))
        given(
            gameRepository.updateEvaluation(
                nn(eq("g1")),
                eq(2),
                eq(907),
                eq(null),
                eq(17),
                eq("d1f3"),
                eq("fairy-stockfish"),
            ),
        ).willReturn(1)
        given(gameMapper.mapToStompDto(fresh)).willReturn(mock(StompGameDto::class.java))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(mock(StompGameShortDto::class.java))

        service.storeEvaluation(event, response)

        verify(gameRepository, never()).save(nn(any(Game::class.java)))
        verify(gameRepository).updateEvaluation("g1", 2, 907, null, 17, "d1f3", "fairy-stockfish")
        // The frame is built from what the row says AFTER the update, not from
        // the snapshot loaded before it.
        verify(gameMapper).mapToStompDto(fresh)
        verify(eventPublisher).publishEvent(nn(any(StompSendEvent::class.java)))
    }

    @Test
    fun `an evaluation for a round that has moved on is kept off the wire`() {
        given(gameRepository.existsById("g1")).willReturn(true)
        given(
            gameRepository.updateEvaluation(anyString(), anyInt(), any(), any(), any(), any(), any()),
        ).willReturn(0)

        service.storeEvaluation(event, response)

        verify(gameRepository, never()).save(nn(any(Game::class.java)))
        verify(eventPublisher, never()).publishEvent(nn(any(StompSendEvent::class.java)))
    }

    @Test
    fun `a move's evaluation is a targeted update of that move alone`() {
        // Written through the entity, it rode on the game's cascade: a snapshot
        // merged back by a move transaction wrote the older, empty evaluation
        // over it (EG-457).
        given(gameRepository.existsById("g1")).willReturn(true)

        service.storeEvaluation(event, response)

        verify(gameRepository).updateMoveEvaluation("g1", 2, 18, 907, null, 17, "d1f3", "fairy-stockfish")
    }

    @Test
    fun `a position before any move evaluates no move`() {
        given(gameRepository.existsById("g1")).willReturn(true)

        service.storeEvaluation(event.copy(moveNumber = null), response)

        verify(gameRepository, never()).updateMoveEvaluation(
            anyString(),
            anyInt(),
            anyInt(),
            any(),
            any(),
            any(),
            any(),
            any(),
        )
    }

    @Test
    fun `nothing is stored for a game that is gone`() {
        given(gameRepository.existsById("g1")).willReturn(false)

        service.storeEvaluation(event, response)

        verify(gameRepository, never()).updateEvaluation(anyString(), anyInt(), any(), any(), any(), any(), any())
    }
}
