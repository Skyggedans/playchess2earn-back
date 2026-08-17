package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.analysis.AnalysisProperties
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant

/**
 * Walks recently concluded staked rounds and records what the detectors notice.
 *
 * It records; it decides nothing. A finding is a lead for a human, and the only
 * path from here to a Tribunal case runs through an admin — deliberately, since
 * collusion evidence includes things a player-moderator panel must never see.
 *
 * Idempotent by upsert on `(type, game, round, side, modelVersion)`: re-running
 * a window rewrites the same rows rather than accumulating duplicates, which is
 * what makes re-scoring after a threshold change simply a matter of bumping the
 * model version.
 */
@Service
class CollusionScanService(
    private val roundRepository: CollusionRoundRepository,
    private val findingRepository: CollusionFindingRepository,
    private val detector: ResignedWinningDetector,
    private val properties: CollusionProperties,
    private val analysisProperties: AnalysisProperties,
    private val antiCheat: AntiCheatProperties,
) {
    private val log = LoggerFactory.getLogger(CollusionScanService::class.java)

    /** Judges one window of rounds; returns how many findings it recorded. */
    @Transactional
    fun scan(): Int {
        if (!antiCheat.enabled || !properties.enabled) return 0

        val rounds =
            roundRepository.findConcludedRounds(
                statuses = CONCESSION_STATUSES,
                since = Instant.now().minus(properties.window),
                // Staked games only: the whole motive here is money.
                minBet = BigDecimal.ZERO,
                limit = properties.scanBatch,
            )

        if (rounds.isEmpty()) return 0

        val recorded = rounds.count { judge(it) }

        if (recorded > 0) {
            log.info("Collusion scan recorded {} finding(s) across {} round(s)", recorded, rounds.size)
        }

        return recorded
    }

    private fun judge(round: ConcludedRound): Boolean {
        val status = statusOf(round) ?: return false
        val conceder = concederSide(status, sideOf(round.getWinnerSide()), round)

        val outcome =
            detector.evaluate(
                status = status,
                fen = round.getFen(),
                evaluationCp = round.getEvaluationCp(),
                evaluationMate = round.getEvaluationMate(),
                conceder = conceder,
                halfMoves = round.getHalfMoves(),
                concludedBy = round.getConcludedBy(),
                isAnalysisEnabled = analysisProperties.enabled,
            )

        if (!outcome.flagged || conceder == null) return false
        if (outcome.isAgreedDraw && !properties.resign.includeAgreedDraws) return false

        return record(round, outcome, conceder)
    }

    /**
     * The side that gave the game up.
     *
     * For a resignation it is the loser. For an agreed draw there is no loser,
     * so it can only come from who proposed it — which is why `concluded_by`
     * exists at all.
     */
    private fun concederSide(
        status: GameStatus,
        winnerSide: GameSide?,
        round: ConcludedRound,
    ): GameSide? =
        if (status == GameStatus.RESIGN) {
            winnerSide?.negate()
        } else {
            when (round.getConcludedBy()) {
                null -> null
                round.getWhiteNickname() -> GameSide.WHITE
                round.getBlackNickname() -> GameSide.BLACK
                else -> null
            }
        }

    /** Returns whether it actually wrote — a finding a human already judged is not rewritten. */
    private fun record(
        round: ConcludedRound,
        outcome: ResignedWinningOutcome,
        conceder: GameSide,
    ): Boolean {
        val type =
            if (outcome.isAgreedDraw) {
                CollusionFindingType.AGREED_DRAW_FROM_WINNING
            } else {
                CollusionFindingType.RESIGNED_FROM_WINNING
            }

        val existing =
            findingRepository.findByTypeAndGameIdAndRoundNumberAndSideAndModelVersion(
                type,
                round.getGameId(),
                round.getRoundNumber(),
                conceder,
                properties.modelVersion,
            )

        // An admin who already looked at this keeps their answer; re-judging the
        // same round must not quietly reopen something that was dismissed.
        if (existing != null && existing.status != CollusionFindingStatus.OPEN) return false

        val finding =
            existing ?: CollusionFinding(
                type = type,
                gameId = round.getGameId(),
                roundNumber = round.getRoundNumber(),
                side = conceder,
            )

        val isWhite = conceder == GameSide.WHITE

        finding.apply {
            nickname = if (isWhite) round.getWhiteNickname() else round.getBlackNickname()
            userId = if (isWhite) round.getWhitePlayerId() else round.getBlackPlayerId()
            opponentNickname = if (isWhite) round.getBlackNickname() else round.getWhiteNickname()
            staked = (round.getBet() ?: BigDecimal.ZERO) > BigDecimal.ZERO
            stake = round.getBet()
            concederCp = outcome.concederCp
            concederMate = outcome.concederMate
            halfMoves = round.getHalfMoves()
            concludedBy = outcome.concludedBy
            modelVersion = properties.modelVersion
        }

        findingRepository.save(finding)

        return true
    }

    private fun statusOf(round: ConcludedRound): GameStatus? = runCatching { GameStatus.valueOf(round.getStatus()) }.getOrNull()

    private fun sideOf(value: String?): GameSide? = value?.let { runCatching { GameSide.valueOf(it) }.getOrNull() }

    private companion object {
        /** Only the two endings somebody chose. */
        private val CONCESSION_STATUSES = listOf(GameStatus.RESIGN.name, GameStatus.DRAW.name)
    }
}
