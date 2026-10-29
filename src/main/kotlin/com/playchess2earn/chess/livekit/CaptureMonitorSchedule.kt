package com.playchess2earn.chess.livekit

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Runs the capture monitor's pass (GR-PRES-17, EG-639) — see
 * [CaptureMonitorService] for what each pass does.
 *
 * On the shared pool, not the realtime scheduler: a pass waits on LiveKit once
 * per board. ShedLock so one replica polls a period; a second would only ask
 * LiveKit for the same rooms again. Every five seconds, a sixth of a lapse, so
 * a mute the webhooks never report is seen long before the lapse it arms runs
 * out.
 */
@Component
class CaptureMonitorSchedule(
    private val monitor: CaptureMonitorService,
) {
    @Scheduled(fixedDelayString = "\${livekit.capture-poll-rate:PT5S}")
    @SchedulerLock(
        name = "captureMonitor",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${livekit.capture-poll-rate:PT5S}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${livekit.capture-poll-rate:PT5S}', 'PT1M')}",
    )
    fun poll() = monitor.pollOnce()
}
