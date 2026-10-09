package com.playchess2earn.chess.shared.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler

/**
 * The two schedulers every `@Scheduled` job runs on (EG-520).
 *
 * - [taskScheduler] (`sched-*`) is the shared pool: every job that names no
 *   scheduler. Spring finds it by its name, since the broker's
 *   `messageBrokerTaskScheduler` is a `TaskScheduler` bean too. A slow job --
 *   the collusion scan, a LiveKit cleanup with its retries, an RPC to a chain
 *   -- holds one thread of several here.
 * - [realtimeScheduler] (`rt-*`) is for the jobs a second matters to, named
 *   with `@Scheduled(scheduler = REALTIME_SCHEDULER)`: the game sweeps that
 *   flag, void and forfeit, the matchmaking and puzzle expiries, the arena's
 *   ticks and the presence sweep. Nothing slow may run there;
 *   ScheduledJobPlacementTest holds the list.
 *
 * Until now there was neither: with two `TaskScheduler` beans and none named
 * `taskScheduler`, Spring ran every job on one fallback thread, and a scan
 * that took five minutes stopped the replica's flags for five minutes.
 *
 * Shutdown is Spring's coordinated default: at context close no job starts
 * again, a running one is left to finish within the lifecycle phase, and only
 * then are the pools shut down, waiting [AWAIT_TERMINATION_SECONDS] more for
 * a job that outlived it. `waitForTasksToCompleteOnShutdown` stays off on
 * purpose: it skips that phase and keeps the one-second jobs firing against a
 * relay and a Redis that are already stopping.
 */
@Configuration
class SchedulingConfig {
    @Bean(name = [SHARED_SCHEDULER])
    fun taskScheduler(
        @Value("\${scheduling.pool-size:8}") poolSize: Int,
    ): ThreadPoolTaskScheduler = scheduler(poolSize, "sched-")

    @Bean(name = [REALTIME_SCHEDULER])
    fun realtimeScheduler(
        @Value("\${scheduling.realtime.pool-size:4}") poolSize: Int,
    ): ThreadPoolTaskScheduler = scheduler(poolSize, "rt-")

    private fun scheduler(
        poolSize: Int,
        threadNamePrefix: String,
    ): ThreadPoolTaskScheduler =
        ThreadPoolTaskScheduler().apply {
            this.poolSize = poolSize
            setThreadNamePrefix(threadNamePrefix)
            setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS)
        }

    companion object {
        /** The name Spring looks a job's default scheduler up by. */
        const val SHARED_SCHEDULER = "taskScheduler"

        /** The scheduler a job names in `@Scheduled(scheduler = ...)` to run on the realtime pool. */
        const val REALTIME_SCHEDULER = "realtimeScheduler"

        private const val AWAIT_TERMINATION_SECONDS = 10
    }
}
