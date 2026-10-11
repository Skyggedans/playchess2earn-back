package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Periodically runs the engine-assistance auto-detector. ShedLock so it runs
 * once per interval cluster-wide, not once per node.
 */
@Component
class TribunalAutoDetectSchedule(
    private val service: TribunalAutoDetectService,
    private val props: TribunalAutoDetectProperties,
    private val antiCheat: AntiCheatProperties,
) {
    @Scheduled(fixedRateString = "\${tribunal.autodetect.check-rate:PT6H}")
    @SchedulerLock(
        name = "tribunalAutoDetect",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${tribunal.autodetect.check-rate:PT6H}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${tribunal.autodetect.check-rate:PT6H}', 'PT10M')}",
    )
    fun runScan() {
        if (!antiCheat.enabled || !props.enabled) return

        service.scan()
    }
}
