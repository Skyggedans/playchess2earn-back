package com.playchess2earn.chess.shared.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.AsyncConfigurer
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import java.util.concurrent.Executor


@Configuration
@EnableAsync
class AsyncConfig : AsyncConfigurer {
    /**
     * Shared pool for short-lived async work (@Async, @ApplicationModuleListener):
     * notifications, chat, websocket subscribe handling, email, game events.
     */
    @Bean(name = ["asyncExecutor"])
    fun asyncExecutor(): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = 5
            maxPoolSize = 10
            queueCapacity = 25
            setThreadNamePrefix("Async-")
            initialize()
        }

        return executor
    }

    /**
     * Dedicated pool for whole-game engine analysis. Isolated from [asyncExecutor]
     * so a burst of long (up to minutes) analysis calls can't starve the realtime
     * async work above. Bounded because the analysis engine, not the app, is the
     * throughput bottleneck.
     */
    @Bean(name = ["analysisExecutor"])
    fun analysisExecutor(
        @Value("\${analysis.executor.core-pool-size:2}") corePool: Int,
        @Value("\${analysis.executor.max-pool-size:4}") maxPool: Int,
        @Value("\${analysis.executor.queue-capacity:100}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = corePool
            maxPoolSize = maxPool
            queueCapacity = queue
            setThreadNamePrefix("analysis-")
            initialize()
        }

        return executor
    }

    /**
     * Dedicated pool for per-move live position evaluation (the eval bar). Kept
     * separate from both [asyncExecutor] (so frequent ~second-long engine calls
     * don't starve realtime work) and [analysisExecutor] (so a burst of finished
     * games queuing minutes-long whole-game analysis can't block live eval). Sized
     * a bit larger since these are frequent and short; the engine still serializes
     * the actual work.
     */
    @Bean(name = ["evaluationExecutor"])
    fun evaluationExecutor(
        @Value("\${analysis.evaluation-executor.core-pool-size:4}") corePool: Int,
        @Value("\${analysis.evaluation-executor.max-pool-size:8}") maxPool: Int,
        @Value("\${analysis.evaluation-executor.queue-capacity:200}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = corePool
            maxPoolSize = maxPool
            queueCapacity = queue
            setThreadNamePrefix("eval-")
            initialize()
        }

        return executor
    }

    /**
     * Dedicated pool for the STOMP SUBSCRIBE side-effects (push initial game
     * state / spectator list / unread notifications / running games on join).
     * These fire once per subscription, so a connection burst (e.g. many
     * spectators) would otherwise flood the shared [asyncExecutor] and get
     * rejected (RejectedExecutionException), starving realtime work. Sized for
     * bursts with a deep queue; the work itself is a short query + a broadcast.
     */
    @Bean(name = ["subscribeExecutor"])
    fun subscribeExecutor(
        @Value("\${websocket.subscribe-executor.core-pool-size:8}") corePool: Int,
        @Value("\${websocket.subscribe-executor.max-pool-size:16}") maxPool: Int,
        @Value("\${websocket.subscribe-executor.queue-capacity:1000}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = corePool
            maxPoolSize = maxPool
            queueCapacity = queue
            setThreadNamePrefix("ws-subscribe-")
            initialize()
        }

        return executor
    }

    /**
     * Keep [asyncExecutor] as the default for @Async / @ApplicationModuleListener;
     * without this, adding more TaskExecutor beans makes Spring fall back to an
     * unbounded SimpleAsyncTaskExecutor for unqualified @Async.
     */
    override fun getAsyncExecutor(): Executor = asyncExecutor()
}
