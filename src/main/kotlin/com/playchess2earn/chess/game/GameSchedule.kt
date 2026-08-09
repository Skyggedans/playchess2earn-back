package com.playchess2earn.chess.game

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Component

@Component
class GameSchedule(
    private val gameService: GameService,
    @param:Qualifier("asyncExecutor") private val executorService: ThreadPoolTaskExecutor,
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    /**
     * Index any timers that predate the KEYS->ZSET switch once the context is
     * up, so games already running at deploy time still time out. Idempotent and
     * safe to run on every node.
     */
    @EventListener(ApplicationReadyEvent::class)
    fun backfillTimerDeadlinesOnStartup() {
        gameService.backfillTimerDeadlines()
    }

    /**
     * Find timers whose deadline has passed via a cheap ZRANGEBYSCORE on the
     * deadline index (replaces a per-second `KEYS timers_cache*` scan that grew
     * with the number of running games and blocked Redis). Per-game dedup across
     * nodes is handled by the Redis claim inside [GameService.checkGameTimers].
     */
    @Scheduled(fixedRate = 1000)
    fun gameTimersChecker() {
        val now = System.currentTimeMillis().toDouble()

        redisTemplate
            .opsForZSet()
            .rangeByScore(GameService.TIMER_DEADLINES, Double.NEGATIVE_INFINITY, now)
            ?.forEach { gameId ->
                executorService.submit {
                    gameService.checkGameTimers(gameId as String)
                }
            }
    }

    /**
     * The same sweep for grace windows: games where a player has been offline
     * long enough to forfeit. Separate index from the move clocks because the two
     * deadlines are independent — whichever expires first ends the game — and
     * per-game dedup across nodes again lives in the Redis claim inside
     * [GameService.checkDisconnectDeadline].
     */
    @Scheduled(fixedRate = 1000)
    fun disconnectDeadlineChecker() {
        val now = System.currentTimeMillis().toDouble()

        redisTemplate
            .opsForZSet()
            .rangeByScore(GamePresenceService.DISCONNECT_DEADLINES, Double.NEGATIVE_INFINITY, now)
            ?.forEach { gameId ->
                executorService.submit {
                    gameService.checkDisconnectDeadline(gameId as String)
                }
            }
    }
}
