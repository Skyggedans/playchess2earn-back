package com.playchess2earn.chess.puzzle

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.fairplay.FairPlayPuzzleReportService
import com.playchess2earn.chess.fairplay.PuzzleFairPlayEvidence
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.Date

/**
 * Feeds paid puzzle results into the fair-play pipeline (EG-818).
 *
 * Called by settlement for every paid session: each player is scored over
 * their rolling window of paid attempts — this session's included — the
 * reading is kept on their seat, and a reading at or over
 * `puzzle.fair-play.report-risk` becomes a fairplay report that holds their
 * payouts until a person clears it. Nothing here sanctions anybody: a
 * confirmed case goes through the Tribunal like any other.
 *
 * Not `@Transactional` itself: it always runs inside settlement's
 * transaction, and its writes belong to it.
 */
@Service
class PuzzleFairPlayService(
    private val attemptRepository: PuzzleAttemptRepository,
    private val playerRepository: PuzzleSessionPlayerRepository,
    private val ratingService: PuzzleRatingService,
    private val scorer: PuzzleRiskScorer,
    private val reports: FairPlayPuzzleReportService,
    private val properties: PuzzleProperties,
) {
    private val json = ObjectMapper()

    /**
     * Scores [players] of a settled [session], keyed by player id. Empty for
     * the free mode, which is never counted, and while the switch is off.
     */
    fun assess(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ): Map<Long, PuzzleRiskScore> {
        val config = properties.fairPlay

        if (!session.mode.isPaid || !config.enabled) return emptyMap()

        val since = Instant.now().minus(config.window)

        return players
            .mapNotNull { player ->
                val playerId = player.id ?: return@mapNotNull null
                val userId = player.user.id ?: return@mapNotNull null
                val window =
                    attemptRepository.findRecentPaidSettled(userId, since, SCORED_RESULTS, PageRequest.of(0, config.windowAttempts))
                val score = scorer.score(ratingService.ratingOf(userId), window.map(::sample))

                val _ =
                    playerRepository.save(
                        player.copy(riskScore = score.score, riskReasons = score.reasons.joinToString(",") { it.name }),
                    )

                if (score.score >= config.reportRisk) report(session, player, userId, score)

                playerId to score
            }.toMap()
    }

    private fun report(
        session: PuzzleSession,
        player: PuzzleSessionPlayer,
        userId: Long,
        score: PuzzleRiskScore,
    ) {
        log.info("Puzzle session {} seat {} scored {} for fair play: {}", session.id, player.seat, score.score, score.reasons)

        reports.record(
            PuzzleFairPlayEvidence(
                sessionId = session.id,
                seat = player.seat,
                userId = userId,
                nickname = player.user.nickname,
                stake = session.stake,
                risk = score.score.toDouble(),
                reasons = score.reasons.map { it.name },
                heldUntil = Date.from(Instant.now().plus(properties.fairPlay.holdFor)),
                detailsJson =
                    json.writeValueAsString(
                        mapOf(
                            "mode" to session.mode.name,
                            "attempts" to score.attempts,
                            "solveZ" to score.solveZ,
                            "hardMedianMsPerMove" to score.hardMedianMsPerMove,
                            "paceRho" to score.paceRho,
                            "subScores" to score.subScores,
                        ),
                    ),
            ),
        )
    }

    private fun sample(attempt: PuzzleAttempt): PuzzleRiskSample =
        PuzzleRiskSample(
            puzzleRating = attempt.puzzle.rating,
            solved = attempt.result == PuzzleAttemptResult.SOLVED,
            elapsedMs = attempt.elapsedMs,
            solverMoves = attempt.puzzle.solverMoveCount,
            hintUsed = attempt.hintUsed,
            clockDriftMs = attempt.clockDriftMs,
            telemetryMoves = attempt.telemetryMoves,
            blurCount = attempt.telemetryBlurCount,
            hiddenMs = attempt.telemetryHiddenMs,
            unhoveredMoves = if (attempt.telemetryPlatform == WEB) attempt.telemetryUnhoveredMoves else 0,
            webdriver = attempt.telemetryWebdriver,
        )

    companion object {
        private val log = LoggerFactory.getLogger(PuzzleFairPlayService::class.java)

        /**
         * The results a window counts. A timeout is left out: the clock ending a
         * session strands whatever puzzle was on the board, which says nothing
         * about how the player solves.
         */
        val SCORED_RESULTS = listOf(PuzzleAttemptResult.SOLVED, PuzzleAttemptResult.FAILED)

        /** A pointer is only expected to hover on the web. */
        private const val WEB = "web"
    }
}
