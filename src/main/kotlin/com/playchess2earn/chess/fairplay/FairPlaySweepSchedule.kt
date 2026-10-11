package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Scores analysed rounds that carry no report at the current model version.
 *
 * Two jobs in one: rounds whose ready-event was lost, and the re-score after
 * `fairplay.model-version` is bumped — to a detector that refuses to compare
 * across versions, a stale report and no report are the same thing.
 *
 * ShedLock so one node claims a batch; re-scoring is idempotent, but paying for
 * it once per replica is not.
 */
@Component
class FairPlaySweepSchedule(
    private val reportRepository: FairPlayReportRepository,
    private val scoringService: FairPlayScoringService,
    private val properties: FairPlayProperties,
    private val antiCheat: AntiCheatProperties,
) {
    private val log = LoggerFactory.getLogger(FairPlaySweepSchedule::class.java)

    @Scheduled(fixedRateString = "\${fairplay.sweep-rate:PT30M}")
    @SchedulerLock(
        name = "fairPlaySweep",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${fairplay.sweep-rate:PT30M}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${fairplay.sweep-rate:PT30M}', 'PT30M')}",
    )
    fun sweep() {
        if (!antiCheat.enabled || !properties.enabled) return

        val rounds =
            reportRepository.findRoundsNeedingScoring(
                variants = properties.variants.map { it.name },
                since = Date.from(Instant.now().minus(properties.sweepWindow)),
                minBet = if (properties.stakedOnly) BigDecimal.ZERO else BigDecimal.ONE.negate(),
                modelVersion = properties.modelVersion,
                limit = properties.sweepBatch,
            )

        if (rounds.isEmpty()) return

        log.info("Scoring {} analysed round(s) for fair play", rounds.size)

        rounds.forEach { round ->
            try {
                scoringService.score(round.getGameId(), round.getRoundNumber())
            } catch (e: Exception) {
                log.warn(
                    "Fair-play scoring failed for game {} round {}: {}",
                    round.getGameId(),
                    round.getRoundNumber(),
                    e.message,
                )
            }
        }
    }
}
