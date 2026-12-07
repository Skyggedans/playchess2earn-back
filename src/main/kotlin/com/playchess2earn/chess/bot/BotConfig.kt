package com.playchess2earn.chess.bot

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/**
 * The bots' own pool (EG-882): an engine search and a move's commit per task,
 * off the scheduler thread. Bounded: when it is full a turn waits for the
 * next tick rather than queueing behind a slow engine.
 */
@Configuration
class BotConfig {
    @Bean(name = [BOT_EXECUTOR])
    fun botExecutor(): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = POOL_SIZE
            maxPoolSize = POOL_SIZE
            queueCapacity = QUEUE_CAPACITY
            setThreadNamePrefix("bot-")
            initialize()
        }

        return executor
    }

    companion object {
        const val BOT_EXECUTOR = "botExecutor"

        private const val POOL_SIZE = 4
        private const val QUEUE_CAPACITY = 50
    }
}
