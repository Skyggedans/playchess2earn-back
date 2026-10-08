package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.analysis.dto.GameAnalysisDto
import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.AnalyzeGameEvent
import com.playchess2earn.chess.shared.event.GameAnalysisReadyEvent
import com.playchess2earn.chess.shared.replica.Replica
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.context.event.EventListener
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import java.time.Clock
import java.time.temporal.ChronoUnit

@Service
class GameAnalysisService(
    private val client: AnalysisEngineClient,
    private val fenReplay: FenReplay,
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val gameRepository: GameRepository,
    private val objectMapper: ObjectMapper,
    private val positionEvaluationRepository: PositionEvaluationRepository,
    private val properties: AnalysisProperties,
    private val autoProperties: AnalysisAutoProperties,
    private val antiCheat: AntiCheatProperties,
    private val eventPublisher: ApplicationEventPublisher,
    @param:Qualifier("analysisExecutor") private val analysisExecutor: ThreadPoolTaskExecutor,
    private val replica: Replica,
    private val clock: Clock,
    @param:Lazy private val self: GameAnalysisService,
) {
    private val log = LoggerFactory.getLogger(GameAnalysisService::class.java)

    /**
     * Return the cached analysis for a game round (defaults to the current
     * round), kicking off the deeper engine pass on first request. Polling is
     * expected: callers see `PENDING` until [onAnalyzeGame] stores a `READY`
     * result.
     */
    @Transactional
    fun getAnalysis(
        gameId: String,
        requestedRound: Int? = null,
    ): GameAnalysisDto {
        val game =
            gameRepository.findById(gameId).orElse(null)
                ?: return GameAnalysisDto(status = STATUS_FAILED)

        val round = requestedRound ?: game.currentRoundNumber
        val existing = gameAnalysisRepository.findById(GameAnalysisId(gameId, round)).orElse(null)

        if (existing != null && existing.status == GameAnalysisStatus.READY) {
            return existing.toDto()
        }

        if (existing != null && existing.status == GameAnalysisStatus.PENDING) {
            return GameAnalysisDto(status = STATUS_PENDING)
        }

        // The current round is still live — nothing to analyze yet. (Past rounds
        // of a rematch series are already finished and can be analyzed.)
        if (round == game.currentRoundNumber && game.status.isInProgress) {
            return GameAnalysisDto(status = STATUS_PENDING)
        }

        if (!properties.enabled) {
            return GameAnalysisDto(status = STATUS_FAILED)
        }

        gameAnalysisRepository.save(
            GameAnalysis(
                gameId = gameId,
                roundNumber = round,
                status = GameAnalysisStatus.PENDING,
                source = GameAnalysisSource.ON_DEMAND,
            ),
        )
        eventPublisher.publishEvent(AnalyzeGameEvent(gameId, round))

        return GameAnalysisDto(status = STATUS_PENDING)
    }

    /**
     * Kick off whole-game analysis after the requesting transaction commits, but
     * hand the heavy work to the dedicated [analysisExecutor] so neither the
     * request thread nor the shared async pool is held during the (potentially
     * minutes-long) engine call. [runAnalysis] does its DB work in short, separate
     * transactions so no DB connection is held across the HTTP call.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onAnalyzeGame(event: AnalyzeGameEvent) {
        analysisExecutor.execute { self.runAnalysis(event) }
    }

    /**
     * Re-queue analyses left PENDING by a crash/restart — the durability the
     * @ApplicationModuleListener republish used to provide, now keyed off our own
     * PENDING rows. Safe to run on every instance: re-running an analysis just
     * overwrites the same (game, round) row.
     *
     * This is a **second replay channel**, independent of Modulith's
     * `event_publication` table, and it is the one that can carry work across the
     * master switch: rows queued as AUTOMATIC while the anti-cheat was running
     * are still sitting PENDING when the process comes back up with it off.
     * Filtered rather than skipped — an on-demand analysis a player asked for is
     * a product feature and must still recover.
     */
    @EventListener(ApplicationReadyEvent::class)
    fun recoverPendingAnalyses() {
        if (!properties.enabled) {
            return
        }

        val pending =
            gameAnalysisRepository
                .findByStatus(GameAnalysisStatus.PENDING)
                .filter { antiCheat.enabled || it.source == GameAnalysisSource.ON_DEMAND }

        if (pending.isEmpty()) {
            return
        }

        log.info("Re-queuing {} pending game analysis result(s) after restart", pending.size)

        pending.forEach { analysis ->
            analysisExecutor.execute {
                self.runAnalysis(AnalyzeGameEvent(analysis.gameId, analysis.roundNumber))
            }
        }
    }

    /** Runs on [analysisExecutor]; holds no DB connection during the engine call. */
    fun runAnalysis(event: AnalyzeGameEvent) {
        if (!properties.enabled) {
            return
        }

        val claim = AnalysisClaim(by = replica.id, at = clock.instant().truncatedTo(ChronoUnit.MICROS))

        try {
            val inputs =
                self.loadInputs(event) ?: run {
                    self.markFailed(event, claim)
                    return
                }

            val response =
                client.analyzeGame(
                    AnalyzeGameRequest(
                        variant = inputs.variant,
                        moveTimeMs = properties.gameMoveTimeMs,
                        fens = inputs.fens,
                        sans = inputs.sans,
                        ucis = inputs.ucis,
                    ),
                )

            self.store(event, claim, response, inputs.fens)
        } catch (e: Exception) {
            log.warn("Failed to analyze game {} round {}: {}", event.gameId, event.roundNumber, e.message)
            self.markFailed(event, claim)
        }
    }

    /**
     * Load and validate the engine inputs in a short read-only transaction so the
     * DB connection is released before the long engine call. Returns null when the
     * round can't be analysed (game gone, positions incomplete, or no moves); the
     * caller marks it FAILED outside this transaction.
     *
     * Positions come from replaying the moves where the variant allows it, and
     * from the stored evaluations otherwise. Replay is preferred because it needs
     * nothing but the move rows: it works on a round that has only just ended —
     * before the last ply's async evaluation lands — and on games played while
     * the engine was switched off entirely.
     */
    @Transactional(readOnly = true)
    fun loadInputs(event: AnalyzeGameEvent): AnalysisInputs? {
        val game = gameRepository.findById(event.gameId).orElse(null) ?: return null
        val moves =
            game.allMoves
                .filter { it.roundNumber == event.roundNumber }
                .sortedBy { it.number }

        if (moves.isEmpty()) {
            log.warn("No moves to analyze for game {} round {}", event.gameId, event.roundNumber)

            return null
        }

        val variant = game.lobby.variant
        val fens = replayedFens(variant, moves) ?: storedFens(event, moves) ?: return null

        return AnalysisInputs(
            variant = mapVariant(variant),
            fens = fens,
            sans = moves.map { it.san ?: "" },
            ucis = moves.map { it.uci },
        )
    }

    private fun replayedFens(
        variant: GameVariant,
        moves: List<GameMove>,
    ): List<String>? {
        if (variant !in autoProperties.replayVariants) return null

        return fenReplay.fensAfterEachPly(variant, moves)
    }

    /**
     * The positions the live evaluator stored, in ply order.
     *
     * Classification infers each move's side from its position in the list, so
     * the FENs must be a complete, in-order sequence. If any is missing, bail out
     * rather than mis-attribute moves.
     */
    private fun storedFens(
        event: AnalyzeGameEvent,
        moves: List<GameMove>,
    ): List<String>? {
        val fenByMoveNumber =
            positionEvaluationRepository
                .findByGameIdAndRoundNumberAndMoveNumberIsNotNullOrderByMoveNumberAsc(
                    event.gameId,
                    event.roundNumber,
                ).associateBy({ it.moveNumber }, { it.fen })

        val missing = moves.firstOrNull { fenByMoveNumber[it.number] == null }

        if (missing != null) {
            log.warn(
                "Incomplete positions for game {} round {} (missing move {})",
                event.gameId,
                event.roundNumber,
                missing.number,
            )

            return null
        }

        return moves.map { fenByMoveNumber.getValue(it.number) }
    }

    data class AnalysisInputs(
        val variant: String,
        val fens: List<String>,
        val sans: List<String>,
        val ucis: List<String>,
    )

    @Transactional
    fun store(
        event: AnalyzeGameEvent,
        claim: AnalysisClaim,
        response: AnalyzeGameResponse,
        fens: List<String>,
    ) {
        val analysis =
            gameAnalysisRepository
                .findById(GameAnalysisId(event.gameId, event.roundNumber))
                .orElse(GameAnalysis(gameId = event.gameId, roundNumber = event.roundNumber, status = GameAnalysisStatus.READY))

        // The engine doesn't echo the FEN; zip the per-ply positions (same order
        // as the analysed moves) back in so the client can render any round.
        val movesWithFen =
            response.moves.mapIndexed { index, move ->
                move.copy(fen = fens.getOrNull(index))
            }

        analysis.apply {
            status = GameAnalysisStatus.READY
            engine = response.engine
            engineVersion = response.engineVersion
            depth = response.depth
            moveTimeMs = response.moveTimeMs
            movesJson = objectMapper.writeValueAsString(movesWithFen)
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

        // After commit, so a consumer reading the row always finds it READY.
        eventPublisher.publishEvent(GameAnalysisReadyEvent(event.gameId, event.roundNumber))
    }

    @Transactional
    fun markFailed(
        event: AnalyzeGameEvent,
        claim: AnalysisClaim,
    ) {
        val analysis =
            gameAnalysisRepository
                .findById(GameAnalysisId(event.gameId, event.roundNumber))
                .orElse(null) ?: return

        analysis.status = GameAnalysisStatus.FAILED
        // Counts the try, not the failure: the sweep re-queues FAILED rounds, and
        // this is what stops an unanalysable game being retried forever.
        analysis.attempts += 1
        gameAnalysisRepository.save(analysis)
    }

    private fun GameAnalysis.toDto(): GameAnalysisDto =
        GameAnalysisDto(
            status = status.name,
            engine = engine,
            depth = depth,
            moveTimeMs = moveTimeMs,
            moves =
                movesJson
                    ?.let { objectMapper.readValue<List<GameMoveAnalysis>>(it) }
                    ?: emptyList(),
            white =
                PlayerAccuracy(
                    accuracy = whiteAccuracy ?: 100.0,
                    acpl = whiteAcpl ?: 0,
                    inaccuracies = whiteInaccuracies ?: 0,
                    mistakes = whiteMistakes ?: 0,
                    blunders = whiteBlunders ?: 0,
                ),
            black =
                PlayerAccuracy(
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
