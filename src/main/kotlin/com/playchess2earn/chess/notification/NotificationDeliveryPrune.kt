package com.playchess2earn.chess.notification

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/**
 * Forgets the notification deliveries older than [RETENTION] (EG-544).
 *
 * A delivery's key only has to outlive the publication that could bring it
 * round again, and a publication is dead after five resubmissions, about half
 * an hour (EG-510). A day leaves ample room, and keeps the table small.
 */
@Component
class NotificationDeliveryPrune(
    private val deliveries: NotificationDeliveries,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(
        fixedDelayString = "\${notifications.deliveries.prune-rate:PT1H}",
        initialDelayString = "\${notifications.deliveries.prune-rate:PT1H}",
    )
    @SchedulerLock(
        name = "notificationDeliveryPrune",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${notifications.deliveries.prune-rate:PT1H}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${notifications.deliveries.prune-rate:PT1H}', 'PT10M')}",
    )
    fun prune() {
        val forgotten = deliveries.forgetBefore(clock.instant().minus(RETENTION))

        if (forgotten > 0) log.debug("Forgot {} notification deliveries older than {}", forgotten, RETENTION)
    }

    companion object {
        val RETENTION: Duration = Duration.ofDays(1)
    }
}
