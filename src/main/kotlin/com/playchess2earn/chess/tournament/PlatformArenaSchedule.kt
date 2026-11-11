package com.playchess2earn.chess.tournament

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Tops up the house schedule (EG-737). ShedLock so it runs once per interval
 * cluster-wide; on the shared pool — it reads and writes rows and no clock
 * waits on it. A short delay after boot rather than none: the page should not
 * wait a whole interval for its arenas on a fresh deploy.
 */
@Component
class PlatformArenaSchedule(
    private val platformArenaService: PlatformArenaService,
) {
    @Scheduled(fixedRateString = "\${tournament.platform.check-rate:PT10M}", initialDelayString = "PT1M")
    @SchedulerLock(
        name = "platformArenaSchedule",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${tournament.platform.check-rate:PT10M}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${tournament.platform.check-rate:PT10M}', 'PT5M')}",
    )
    fun topUp() {
        try {
            // How many were made is the log's to say; the tick has nobody to tell.
            val _ = platformArenaService.ensureSchedule(Instant.now())
        } catch (e: Exception) {
            log.warn("Could not top up the platform schedule: {}", e.message)
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(PlatformArenaSchedule::class.java)
    }
}
