package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Finds concluded rounds that still have no usable analysis and queues them.
 *
 * Two different holes, one mechanism: a conclusion event that never reached
 * the listener, and the whole history of games played while `analysis.enabled`
 * was off. Both look identical from the database — a finished round with no
 * row, or a FAILED one due a retry — so both are healed by the same query. A
 * submission the analysis pool shed under load is a PENDING row instead, and
 * [GameAnalysisService.recoverPendingAnalyses] re-queues it.
 */
@Service
class GameAnalysisBackfillService(
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val autoService: GameAnalysisAutoService,
    private val properties: AnalysisProperties,
    private val auto: AnalysisAutoProperties,
    private val antiCheat: AntiCheatProperties,
) {
    private val log = LoggerFactory.getLogger(GameAnalysisBackfillService::class.java)

    /** Queues at most `sweepBatch` rounds; returns how many it took on. */
    @IgnorableReturnValue
    fun sweep(): Int {
        if (!antiCheat.enabled || !properties.enabled || !auto.enabled) return 0

        val now = Instant.now()

        val rounds =
            gameAnalysisRepository.findRoundsNeedingAnalysis(
                statuses = GameStatus.FINISHED.map { it.name },
                variants = auto.variants.map { it.name },
                since = now.minus(auto.backfillWindow),
                retryBefore = Date.from(now.minus(auto.retryAfter)),
                // A stake is `bet > 0`; a negative floor takes every game instead.
                minBet = if (auto.stakedOnly) BigDecimal.ZERO else BigDecimal.ONE.negate(),
                minPlies = auto.minPlies,
                maxAttempts = auto.maxAttempts,
                limit = auto.sweepBatch,
            )

        if (rounds.isEmpty()) return 0

        log.info("Queuing {} round(s) for post-game analysis", rounds.size)

        rounds.forEach { autoService.submit(it.getGameId(), it.getRoundNumber()) }

        // Deliberately not logged as "all caught up": the batch is a ceiling, so a
        // full batch means there is very likely more waiting for the next tick.
        return rounds.size
    }
}
