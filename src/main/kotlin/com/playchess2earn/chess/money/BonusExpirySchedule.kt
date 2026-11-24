package com.playchess2earn.chess.money

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Voids promotion bonuses still held at their expiry (EG-815). Single
 * instance cluster-wide via @SchedulerLock. A grant past its expiry that the
 * sweep has not reached yet cannot convert in between: the wagering path
 * voids it too.
 */
@Component
class BonusExpirySchedule(
    private val bonusService: BonusService,
) {
    private val log = LoggerFactory.getLogger(BonusExpirySchedule::class.java)

    @Scheduled(fixedDelayString = "\${money.bonus-expiry.check-rate-ms:3600000}")
    @SchedulerLock(
        name = "bonusExpiry",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${money.bonus-expiry.check-rate-ms:3600000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${money.bonus-expiry.check-rate-ms:3600000}', 'PT10M')}",
    )
    fun expire() {
        val expired = bonusService.expireDue()

        if (expired > 0) log.info("{} promotion bonuses expired unconverted", expired)
    }
}
