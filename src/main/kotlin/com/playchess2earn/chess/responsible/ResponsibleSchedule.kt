package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.event.ResponsibleBreakEndedEvent
import com.playchess2earn.chess.shared.event.ResponsibleLimitRaiseAppliedEvent
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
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
 * `ReferralPayoutSchedule` established.
 */
@Component
class ResponsibleSchedule(
    private val responsibleLimitsService: ResponsibleLimitsService,
    private val responsibleBreakService: ResponsibleBreakService,
    private val responsibleLimitChangeRepository: ResponsibleLimitChangeRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${responsible.raise-notice-rate-ms:60000}")
    @SchedulerLock(name = "responsibleNotices", lockAtLeastFor = "PT30S", lockAtMostFor = "PT5M")
    fun announce() {
        val now = Date()

        responsibleLimitChangeRepository.findDueIds(now).forEach { changeId ->
            try {
                val applied = responsibleLimitsService.materialize(changeId) ?: return@forEach

                eventPublisher.publishEvent(
                    ResponsibleLimitRaiseAppliedEvent(
                        userId = applied.userId,
                        field = applied.field.name,
                        toUsd = applied.toUsd,
                    ),
                )
            } catch (e: Exception) {
                log.warn("Limit raise {} could not be applied: {}", changeId, e.message)
            }
        }

        responsibleBreakService.endedTimeoutIds(now).forEach { breakId ->
            try {
                val ended = responsibleBreakService.markEndedNotified(breakId) ?: return@forEach

                eventPublisher.publishEvent(ResponsibleBreakEndedEvent(userId = ended.userId))
            } catch (e: Exception) {
                log.warn("Timeout {} could not be announced: {}", breakId, e.message)
            }
        }
    }
}
