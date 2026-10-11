package com.playchess2earn.chess.responsible

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.Date

/**
 * Tells a player their limit raise has landed, and that their timeout is over.
 *
 * **This is not what makes either of those true.** A raise takes effect the
 * moment its 24 hours pass and a timeout stops binding the moment it runs out —
 * both computed on read, so if this schedule is down for a day the limits and
 * the pause still behave exactly as promised. All it does here is announce them
 * and tidy the row.
 *
 * Orchestration only, one transaction and one try/catch per row, in the shape
 * `ReferralPayoutSchedule` established. Each notice is published by the
 * service, inside the row's transaction (EG-547): its listener is a module
 * listener, and one published here, after the commit, was heard only when the
 * resubmission job picked it up.
 */
@Component
class ResponsibleSchedule(
    private val responsibleLimitsService: ResponsibleLimitsService,
    private val responsibleBreakService: ResponsibleBreakService,
    private val responsibleLimitChangeRepository: ResponsibleLimitChangeRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${responsible.raise-notice-rate-ms:60000}")
    @SchedulerLock(
        name = "responsibleNotices",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${responsible.raise-notice-rate-ms:60000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${responsible.raise-notice-rate-ms:60000}', 'PT5M')}",
    )
    fun announce() {
        val now = Date()

        responsibleLimitChangeRepository.findDueIds(now).forEach { changeId ->
            try {
                responsibleLimitsService.materialize(changeId)
            } catch (e: Exception) {
                log.warn("Limit raise {} could not be applied: {}", changeId, e.message)
            }
        }

        responsibleBreakService.endedTimeoutIds(now).forEach { breakId ->
            try {
                responsibleBreakService.markEndedNotified(breakId)
            } catch (e: Exception) {
                log.warn("Timeout {} could not be announced: {}", breakId, e.message)
            }
        }
    }
}
