package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Runs the collusion scan periodically. ShedLock so one node claims a window —
 * the scan is idempotent, but paying for it once per replica is not free.
 *
 * Never with the boot (EG-520): it reads every account and ran for five
 * minutes on the stand's, at every deploy, on whichever replica won the lock.
 * It runs on the shared pool now, but a replica that has just started has
 * better things to do with its database connections.
 */
@Component
class CollusionScanSchedule(
    private val service: CollusionScanService,
    private val graphService: AccountLinkGraphService,
    private val pairService: CollusionPairService,
    private val properties: CollusionProperties,
    private val antiCheat: AntiCheatProperties,
) {
    @Scheduled(
        fixedRateString = "\${collusion.scan-rate:PT6H}",
        initialDelayString = "\${collusion.scan-initial-delay:PT10M}",
    )
    @SchedulerLock(
        name = "collusionScan",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${collusion.scan-rate:PT6H}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${collusion.scan-rate:PT6H}', 'PT30M')}",
    )
    fun runScan() {
        if (!antiCheat.enabled || !properties.enabled) return

        // Each half is guarded on its own: a failure in one is a gap in one
        // signal, not a reason for the whole scan to stop producing.
        runCatching { service.scan() }
            .onFailure { log.warn("Collusion round scan failed: {}", it.message) }

        // The graph runs before the pair scan: a link between two accounts is one
        // of the pair detector's inputs, and a stale one is worth less.
        runCatching { graphService.rebuild() }
            .onFailure { log.warn("Account-link graph rebuild failed: {}", it.message) }

        runCatching { pairService.scan() }
            .onFailure { log.warn("Collusion pair scan failed: {}", it.message) }
    }

    private companion object {
        private val log = org.slf4j.LoggerFactory.getLogger(CollusionScanSchedule::class.java)
    }
}
