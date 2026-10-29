package com.playchess2earn.chess.livekit

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Runs the recording retention sweep (EG-639) — see
 * [RecordingRetentionService] for what is kept and for how long.
 *
 * On the shared pool: it waits on the bucket and on the tribunal's tables, and
 * an hour late is still well inside a 30-day window. ShedLock so one replica
 * sweeps a period; two would delete the same objects and stamp the same rows,
 * harmless but paid twice.
 */
@Component
class RecordingRetentionSchedule(
    private val service: RecordingRetentionService,
) {
    @Scheduled(fixedDelayString = "\${livekit.recording-retention-sweep-rate:PT1H}")
    @SchedulerLock(
        name = "recordingRetention",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${livekit.recording-retention-sweep-rate:PT1H}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${livekit.recording-retention-sweep-rate:PT1H}', 'PT30M')}",
    )
    fun sweep() {
        try {
            val purged = service.purgeExpired(Instant.now())

            if (purged > 0) {
                log.info("Recording retention sweep purged {} recordings", purged)
            }
        } catch (e: Exception) {
            // The rows read so far are purged or untouched, and the next pass
            // starts again from the oldest.
            log.warn("Recording retention sweep failed: {}", e.message)
        }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(RecordingRetentionSchedule::class.java)
    }
}
