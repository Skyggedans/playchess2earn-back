package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.analysis.dto.GameAnalysisDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.AnalyzeGameEvent
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional


@Service
class GameAnalysisService(
    private val client: AnalysisEngineClient,
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val gameRepository: GameRepository,
    private val objectMapper: ObjectMapper,
    private val positionEvaluationRepository: PositionEvaluationRepository,
    private val properties: AnalysisProperties,
    private val eventPublisher: ApplicationEventPublisher,
    @param:Lazy private val self: GameAnalysisService,
) {
    private val log = LoggerFactory.getLogger(GameAnalysisService::class.java)

    /**
     * Return the cached analysis for the game's current round, kicking off the
     * deeper engine pass on first request. Polling is expected: callers see
     * `PENDING` until the [onAnalyzeGame] listener stores a `READY` result.
     */
    @Transactional
    fun getAnalysis(gameId: String): GameAnalysisDto {
        val game = gameRepository.findById(gameId).orElse(null)
            ?: return GameAnalysisDto(status = STATUS_FAILED)

        val round = game.currentRoundNumber
        val existing = gameAnalysisRepository.findById(gameId).orElse(null)

        if (existing != null && existing.roundNumber == round && existing.status == GameAnalysisStatus.READY) {
            return existing.toDto()
        }

        if (existing != null && existing.roundNumber == round && existing.status == GameAnalysisStatus.PENDING) {
            return GameAnalysisDto(status = STATUS_PENDING)
        }

        // The board is still live — nothing to analyze yet.
        if (game.status.isInProgress) {
            return GameAnalysisDto(status = STATUS_PENDING)
        }

        if (!properties.enabled) {
            return GameAnalysisDto(status = STATUS_FAILED)
        }

        val pending = (existing ?: GameAnalysis(gameId = gameId, roundNumber = round, status = GameAnalysisStatus.PENDING))
            .apply {
                roundNumber = round
                status = GameAnalysisStatus.PENDING
            }

        gameAnalysisRepository.save(pending)
        eventPublisher.publishEvent(AnalyzeGameEvent(gameId, round))

        return GameAnalysisDto(status = STATUS_PENDING)
    }

    @ApplicationModuleListener
    fun onAnalyzeGame(event: AnalyzeGameEvent) {
        if (!properties.enabled) {
            return
        }

        try {
            val game = gameRepository.findById(event.gameId).orElse(null) ?: return
            val evaluations = positionEvaluationRepository
                .findByGameIdAndRoundNumberAndMoveNumberIsNotNullOrderByMoveNumberAsc(
                    event.gameId,
                    event.roundNumber,
                )

            val fenByMoveNumber = evaluations.associateBy({ it.moveNumber }, { it.fen })
            val moves = game.allMoves
                .filter { it.roundNumber == event.roundNumber }
                .sortedBy { it.number }

            // Classification infers each move's side from its position in the
            // list, so the FENs must be a complete, in-order ply sequence. If
            // any position wasn't stored (analysis lagging / disabled), bail out
            // rather than mis-attribute moves.
            val fens = ArrayList<String>(moves.size)
            val sans = ArrayList<String>(moves.size)
            val ucis = ArrayList<String>(moves.size)

            for (move in moves) {
                val fen = fenByMoveNumber[move.number]

                if (fen == null) {
                    log.warn(
                        "Incomplete positions for game {} round {} (missing move {})",
                        event.gameId,
                        event.roundNumber,
                        move.number,
                    )
                    self.markFailed(event)
                    return
                }

                fens.add(fen)
                sans.add(move.san ?: "")
                ucis.add(move.uci)
            }

            if (fens.isEmpty()) {
                log.warn("No moves to analyze for game {} round {}", event.gameId, event.roundNumber)
                self.markFailed(event)
                return
            }

            val response = client.analyzeGame(
                AnalyzeGameRequest(
                    variant = mapVariant(game.lobby.variant),
                    moveTimeMs = properties.gameMoveTimeMs,
                    fens = fens,
                    sans = sans,
                    ucis = ucis,
                )
            )

            self.store(event, response)
        } catch (e: Exception) {
            log.warn("Failed to analyze game {} round {}: {}", event.gameId, event.roundNumber, e.message)
            self.markFailed(event)
        }
    }

    @Transactional
    fun store(event: AnalyzeGameEvent, response: AnalyzeGameResponse) {
        val analysis = gameAnalysisRepository.findById(event.gameId).orElse(null)
            ?: GameAnalysis(gameId = event.gameId, roundNumber = event.roundNumber, status = GameAnalysisStatus.READY)

        analysis.apply {
            roundNumber = event.roundNumber
            status = GameAnalysisStatus.READY
            engine = response.engine
            depth = response.depth
            moveTimeMs = response.moveTimeMs
            movesJson = objectMapper.writeValueAsString(response.moves)
            whiteAccuracy = response.white.accuracy
            whiteAcpl = response.white.acpl
            whiteInaccuracies = response.white.inaccuracies
            whiteMistakes = response.white.mistakes
            whiteBlunders = response.white.blunders
            blackAccuracy = response.black.accuracy
            blackAcpl = response.black.acpl
            blackInaccuracies = response.black.inaccuracies
            blackMistakes = response.black.mistakes
            blackBlunders = response.black.blunders
        }

        gameAnalysisRepository.save(analysis)
    }

    @Transactional
    fun markFailed(event: AnalyzeGameEvent) {
        val analysis = gameAnalysisRepository.findById(event.gameId).orElse(null) ?: return

        analysis.status = GameAnalysisStatus.FAILED
        gameAnalysisRepository.save(analysis)
    }

    private fun GameAnalysis.toDto(): GameAnalysisDto =
        GameAnalysisDto(
            status = status.name,
            engine = engine,
            depth = depth,
            moveTimeMs = moveTimeMs,
            moves = movesJson
                ?.let { objectMapper.readValue<List<GameMoveAnalysis>>(it) }
                ?: emptyList(),
            white = PlayerAccuracy(
                accuracy = whiteAccuracy ?: 100.0,
                acpl = whiteAcpl ?: 0,
                inaccuracies = whiteInaccuracies ?: 0,
                mistakes = whiteMistakes ?: 0,
                blunders = whiteBlunders ?: 0,
            ),
            black = PlayerAccuracy(
                accuracy = blackAccuracy ?: 100.0,
                acpl = blackAcpl ?: 0,
                inaccuracies = blackInaccuracies ?: 0,
                mistakes = blackMistakes ?: 0,
                blunders = blackBlunders ?: 0,
            ),
        )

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
        private const val STATUS_PENDING = "PENDING"
        private const val STATUS_FAILED = "FAILED"
    }
}
