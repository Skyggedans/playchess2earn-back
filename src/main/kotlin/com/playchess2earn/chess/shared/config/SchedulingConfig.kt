package com.playchess2earn.chess.shared.config

import org.springframework.context.annotation.Configuration

@Configuration
class SchedulingConfig {
    companion object {
        /** The scheduler a job names in `@Scheduled(scheduler = ...)` to run on the realtime pool. */
        const val REALTIME_SCHEDULER = "realtimeScheduler"
    }
}
