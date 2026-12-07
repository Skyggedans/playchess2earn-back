package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.event.AnalyzeGameEvent
import com.playchess2earn.chess.shared.event.GameConcludedEvent
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Lazy
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.concurrent.RejectedExecutionException

/**
 * Runs the deep engine pass on every concluded staked round, without anyone
 * opening the analysis screen.
 *
 * The on-demand path only ever analyses games somebody looked at, which makes it
 * useless as fair-play input — the games worth studying are the ones nobody
 * reports. This is the other end: the game ending is what schedules the work.
 *
 * Deliberately an `@ApplicationModuleListener` and not a plain
 * `@TransactionalEventListener`: it is durable through `event_publication`, so a
 * crash between the game's commit and the enqueue is replayed on restart. That
 * is the opposite trade-off from [AnalysisService.onEvaluatePosition], where a
 * dropped live evaluation is cheaper than the bookkeeping.
 */
@Service
class GameAnalysisAutoService(
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val gameAnalysisService: GameAnalysisService,
    private val properties: AnalysisProperties,
    private val auto: AnalysisAutoProperties,
    private val antiCheat: AntiCheatProperties,
    @param:Qualifier("analysisExecutor") private val analysisExecutor: ThreadPoolTaskExecutor,
    @param:Lazy private val self: GameAnalysisAutoService,
) {
    private val log = LoggerFactory.getLogger(GameAnalysisAutoService::class.java)

    @ApplicationModuleListener
    fun onGameConcluded(event: GameConcludedEvent) {
        if (!isEligible(event)) return

        submit(event.gameId, event.roundNumber)
    }

    /**
     * Claims a round for analysis, or declines because it is already claimed.
     *
     * Idempotent by design — the conclusion event is re-published on every
     * terminal save, so a rematch series announces its earlier rounds again, and
     * the sweep runs over the same rows. A PENDING, RUNNING or READY round is
     * left alone;
     * a FAILED one is retried only once it is out of its backoff and under the
     * attempt ceiling.
     */
    @Transactional
    fun enqueue(
        gameId: String,
        roundNumber: Int,
    ): Boolean {
        val existing = gameAnalysisRepository.findById(GameAnalysisId(gameId, roundNumber)).orElse(null)

        if (existing != null && !isRetryable(existing)) return false

        val analysis =
            existing ?: GameAnalysis(
                gameId = gameId,
                roundNumber = roundNumber,
                status = GameAnalysisStatus.PENDING,
            )

        analysis.status = GameAnalysisStatus.PENDING
        analysis.source = GameAnalysisSource.AUTOMATIC
        gameAnalysisRepository.save(analysis)

        return true
    }

    /**
     * Enqueues a round and hands it to the analysis pool.
     *
     * A rejected submission is not an error: the row stays PENDING and the
     * recovery pass ([GameAnalysisService.recoverPendingAnalyses]) picks it up. The real throughput ceiling is the engine
     * pool behind the analysis service, not this queue, so shedding here is the
     * pressure valve rather than a failure.
     */
    fun submit(
        gameId: String,
        roundNumber: Int,
    ) {
        if (!self.enqueue(gameId, roundNumber)) return

        try {
            analysisExecutor.execute {
                gameAnalysisService.runAnalysis(AnalyzeGameEvent(gameId, roundNumber))
            }
        } catch (e: RejectedExecutionException) {
            log.debug(
                "Analysis queue full; leaving game {} round {} pending for the sweep ({})",
                gameId,
                roundNumber,
                e.message,
            )
        }
    }

    /**
     * The master switch gates this pass but not [GameAnalysisService] itself:
     * analysis a player asked for by opening the analysis screen is a product
     * feature, while this sweep over every concluded staked round exists to feed
     * the detector. Turning the anti-cheat off should stop the second and leave
     * the first alone.
     */
    fun isEligible(event: GameConcludedEvent): Boolean =
        antiCheat.enabled &&
            properties.enabled &&
            auto.enabled &&
            (!auto.stakedOnly || event.staked) &&
            // A bot's game (EG-882) is no evidence about anyone, and the
            // engine time is the bots' own moves'.
            !event.botGame &&
            event.variant in auto.variants &&
            event.plies >= auto.minPlies

    private fun isRetryable(analysis: GameAnalysis): Boolean =
        analysis.status == GameAnalysisStatus.FAILED && analysis.attempts < auto.maxAttempts
}
