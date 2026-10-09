package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.game.GameMapper
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.EvaluatePositionEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import org.slf4j.LoggerFactory
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener


@Service
class AnalysisService(
    private val cacheManager: CacheManager,
    private val client: AnalysisEngineClient,
    private val gameMapper: GameMapper,
    private val gameRepository: GameRepository,
    private val positionEvaluationRepository: PositionEvaluationRepository,
    private val properties: AnalysisProperties,
    private val roundRepository: GameRoundRepository,
    private val eventPublisher: ApplicationEventPublisher,
    @param:Lazy private val self: AnalysisService,
) {
    private val log = LoggerFactory.getLogger(AnalysisService::class.java)

    /**
     * Evaluate one position after the move that triggered it commits, on the
     * dedicated [evaluationExecutor] rather than the shared async pool. The engine
     * call runs outside any transaction so it holds no DB connection for its ~1s
     * duration; [storeEvaluation] opens its own short transaction for the writes.
     *
     * Unlike whole-game analysis there is no PENDING row to reap, so this is
     * best-effort: a crash mid-evaluation drops that position's eval (only the
     * post-game analysis of that round is affected, never live play).
     */
    @Async("evaluationExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onEvaluatePosition(event: EvaluatePositionEvent) {
        if (!properties.enabled) {
            return
        }

        try {
            val response = client.analyze(
                AnalyzePositionRequest(
                    fen = event.fen,
                    variant = mapVariant(event.variant),
                    moveTimeMs = properties.moveTimeMs,
                )
            )

            self.storeEvaluation(event, response)
        } catch (e: Exception) {
            log.warn(
                "Failed to analyze game {} round {} move {}: {}",
                event.gameId,
                event.roundNumber,
                event.moveNumber,
                e.message,
            )
        }
    }

    @Transactional
    fun storeEvaluation(event: EvaluatePositionEvent, response: AnalyzePositionResponse) {
        if (!gameRepository.existsById(event.gameId)) return
        val engine = response.engine ?: DEFAULT_ENGINE_NAME

        positionEvaluationRepository.save(
            PositionEvaluation(
                gameId = event.gameId,
                roundNumber = event.roundNumber,
                moveNumber = event.moveNumber,
                fen = event.fen,
                variant = event.variant,
                engine = engine,
                engineVersion = response.engineVersion,
                depth = response.depth,
                moveTimeMs = properties.moveTimeMs,
                cp = response.cp,
                mate = response.mate,
                bestMove = response.bestMove,
            )
        )

        // The move's own evaluation, by a targeted update: its columns are not
        // updatable through the entity, so the game snapshot a move transaction
        // merges back cannot write an older value over this one (EG-457).
        if (event.moveNumber != null) {
            gameRepository.updateMoveEvaluation(
                event.gameId,
                event.roundNumber,
                event.moveNumber,
                response.cp,
                response.mate,
                response.depth,
                response.bestMove,
                engine,
            )
        }

        // The round's own copy, targeted too (EG-519): a round read here and
        // saved whole wrote its result, money and rating stamp back as they
        // were when it was read, over a resignation or a timeout that had
        // ended it since. The round it was asked about, whichever the game is
        // on now.
        roundRepository.updateEvaluation(
            event.gameId,
            event.roundNumber,
            response.cp,
            response.mate,
            response.depth,
            response.bestMove,
            engine,
        )

        // The game row's own evaluation columns — a targeted update, never the
        // snapshot loaded above written back whole: a move, a resignation or a
        // timeout committed since would have been overwritten by it. The update
        // is gated on the round; an evaluation for a round that has since been
        // replaced by a rematch is not the new board's, and is kept off it and
        // off the wire. (The update clears the context.)
        val updated =
            gameRepository.updateEvaluation(
                event.gameId,
                event.roundNumber,
                response.cp,
                response.mate,
                response.depth,
                response.bestMove,
                engine,
            )

        if (updated == 0) return

        val fresh = gameRepository.findById(event.gameId).orElse(null) ?: return

        cacheManager.getCache(CACHE_GAMES)?.evict(event.gameId)
        eventPublisher.publishEvent(
            StompSendEvent(
                String.format(TOPIC_GAME_ID, event.gameId),
                gameMapper.mapToStompShortDto(gameMapper.mapToStompDto(fresh)),
            ),
        )
    }

    private fun mapVariant(variant: GameVariant): String =
        when (variant) {
            GameVariant.CLASSIC -> "chess"
            GameVariant.CRAZY_HOUSE -> "crazyhouse"
            GameVariant.CHESS_960 -> "chess960"
            GameVariant.KING_OF_HILL -> "kingofthehill"
            GameVariant.THREE_CHECK -> "3check"
            GameVariant.ANTICHESS -> "antichess"
            GameVariant.ATOMIC -> "atomic"
            GameVariant.HORDE -> "horde"
            GameVariant.RACING_KINGS -> "racingkings"
        }

    private companion object {
        private const val CACHE_GAMES = "games_cache"
        private const val DEFAULT_ENGINE_NAME = "fairy-stockfish"
        private const val TOPIC_GAME_ID = "/topic/game/%s"
    }
}
