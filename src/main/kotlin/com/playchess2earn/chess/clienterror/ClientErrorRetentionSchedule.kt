package com.playchess2earn.chess.clienterror

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Runs the client-error retention sweep. ShedLock so one node claims a
 * window — the sweep is idempotent, but paying for the scan once per replica
 * is not free.
 *
 * Unlike chat, there is no "keep forever" here: diagnostics rows carry an IP
 * and a User-Agent, and a table nobody reads must not grow without bound.
 */
@Component
class ClientErrorRetentionSchedule(
    private val service: ClientErrorService,
) {
    @Scheduled(fixedRateString = "\${client-errors.sweep-rate:PT6H}")
    @SchedulerLock(
        name = "clientErrorRetention",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${client-errors.sweep-rate:PT6H}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${client-errors.sweep-rate:PT6H}', 'PT30M')}",
    )
    fun sweep() {
        runCatching { service.sweep() }
            .onFailure { log.warn("Client error retention sweep failed: {}", it.message) }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(ClientErrorRetentionSchedule::class.java)
    }
}
