package com.playchess2earn.chess.tribunal

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.Date

/**
 * Closes cases nobody is going to finish.
 *
 * Until this existed, `closes_at` was written at open and read by nothing. A case
 * missing one of five votes stayed OPEN forever — and because
 * [PayoutHoldAdapter] withholds auto-approval while an engine case is open, the
 * accused player's withdrawals waited exactly as long. One reviewer going quiet
 * froze somebody's payouts permanently.
 *
 * The same pass drains ESCALATED, which was equally terminal: nothing picks a
 * split panel up, because there is no staff queue to pick it up with.
 *
 * Deliberately NOT gated on `antiCheat.enabled`, unlike [TribunalAutoDetectSchedule].
 * That flag stops the machine ACCUSING people; this only finishes hearings a human
 * or the detector already opened, and leaving them open forever is the bug being
 * fixed here.
 *
 * Orchestration only — one transaction and one try/catch per case, in the shape
 * `ResponsibleSchedule` established. ShedLock so a cluster sweeps once per
 * interval rather than once per node.
 */
@Component
class TribunalTimeoutSchedule(
    private val service: TribunalService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${tribunal.timeout-sweep-rate:PT5M}")
    @SchedulerLock(
        name = "tribunalTimeout",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${tribunal.timeout-sweep-rate:PT5M}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${tribunal.timeout-sweep-rate:PT5M}', 'PT10M')}",
    )
    fun sweep() {
        service.timedOutCaseIds(Date()).forEach { caseId ->
            try {
                if (service.resolveOnTimeout(caseId)) {
                    log.info("Tribunal case {} closed on timeout", caseId)
                }
            } catch (e: Exception) {
                // One case that cannot be closed must not stop the rest of the
                // sweep — the whole point is that nothing stays stuck.
                log.warn("Tribunal case {} could not be closed on timeout: {}", caseId, e.message)
            }
        }
    }
}
