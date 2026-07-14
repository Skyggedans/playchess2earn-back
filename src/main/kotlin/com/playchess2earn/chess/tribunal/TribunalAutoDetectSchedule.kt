package com.playchess2earn.chess.tribunal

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
) {
    @Scheduled(fixedRateString = "\${tribunal.autodetect.check-rate:PT6H}")
    @SchedulerLock(name = "tribunalAutoDetect", lockAtLeastFor = "PT30S", lockAtMostFor = "PT10M")
    fun runScan() {
        if (!props.enabled) return

        service.scan()
    }
}
