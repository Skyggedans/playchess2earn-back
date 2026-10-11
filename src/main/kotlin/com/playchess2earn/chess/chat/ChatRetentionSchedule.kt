package com.playchess2earn.chess.chat

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Runs the chat retention sweep. ShedLock so one node claims a window — the
 * sweep is idempotent, but paying for the scan once per replica is not free.
 *
 * A no-op until `chat.limits.retention` is set, so the default remains "keep
 * everything" and turning it on is a deliberate decision with a number attached.
 */
@Component
class ChatRetentionSchedule(
    private val service: ChatRetentionService,
    private val limits: ChatLimitsProperties,
) {
    @Scheduled(fixedRateString = "\${chat.limits.retention-sweep-rate:PT6H}")
    @SchedulerLock(
        name = "chatRetention",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${chat.limits.retention-sweep-rate:PT6H}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${chat.limits.retention-sweep-rate:PT6H}', 'PT30M')}",
    )
    fun sweep() {
        if (limits.retention == null) return

        runCatching { service.sweep() }
            .onFailure { log.warn("Chat retention sweep failed: {}", it.message) }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(ChatRetentionSchedule::class.java)
    }
}
