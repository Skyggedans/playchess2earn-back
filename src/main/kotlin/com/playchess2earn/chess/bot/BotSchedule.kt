package com.playchess2earn.chess.bot

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * The bots' two clocks (EG-882), each run once per period across the cluster.
 *
 * The tick only finds work and hands it to the bots' pool, so it is fast
 * however slow the engine is; the claims in [BotPlayer] keep a turn from
 * being played twice even when the other replica's tick comes next.
 */
@Component
class BotSchedule(
    private val player: BotPlayer,
    private val showcase: BotShowcaseService,
) {
    @Scheduled(fixedRateString = "\${bots.tick-ms:1000}")
    @SchedulerLock(
        name = "botTick",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${bots.tick-ms:1000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${bots.tick-ms:1000}', 'PT10S')}",
    )
    fun tick() {
        try {
            player.tick()
        } catch (e: Exception) {
            // One bad board must not stop the bots on every other one.
            log.warn("Bot tick failed: {}", e.message)
        }
    }

    @Scheduled(fixedRateString = "\${bots.showcase.check-rate:PT20S}", initialDelayString = "\${bots.showcase.check-rate:PT20S}")
    @SchedulerLock(
        name = "botShowcase",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${bots.showcase.check-rate:PT20S}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${bots.showcase.check-rate:PT20S}', 'PT1M')}",
    )
    fun topUpShowcase() {
        try {
            val opened = showcase.topUp()

            if (opened > 0) log.info("Opened {} bot showcase board(s)", opened)
        } catch (e: Exception) {
            log.warn("Bot showcase top-up failed: {}", e.message)
        }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(BotSchedule::class.java)
    }
}
