package com.playchess2earn.chess.schedulers

import com.playchess2earn.chess.service.GameService
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Component

@Component
class GameSchedule(
    private val gameService: GameService,
    @Qualifier("asyncExecutor") private val executorService: ThreadPoolTaskExecutor,
    private val redisTemplate: RedisTemplate<String, Any>
) {
    @Scheduled(fixedRate = 200)
    fun gameTimersChecker() {
        redisTemplate
            .keys("$CACHE_GAME_TIMERS*")
            .parallelStream()
            .forEach { key: String ->
                executorService.submit {
                    val gameId = key.split("::".toRegex(), 2).last()

                    gameService.checkGameTimers(gameId)
                }
            }
    }

    companion object {
        private const val CACHE_GAME_TIMERS = "timers_cache"
    }
}
