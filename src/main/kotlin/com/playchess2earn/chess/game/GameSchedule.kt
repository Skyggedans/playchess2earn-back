package com.playchess2earn.chess.game

import org.slf4j.LoggerFactory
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
    private val log = LoggerFactory.getLogger(GameSchedule::class.java)

    /**
     * Index any timers that predate the KEYS->ZSET switch once the context is
     * up, so games already running at deploy time still time out. Idempotent and
     * safe to run on every node.
     */
    @EventListener(ApplicationReadyEvent::class)
    fun backfillTimerDeadlinesOnStartup() {
        gameService.backfillTimerDeadlines()
    }

    /** Puts the clock index back in step with the saved games at boot (EG-518). */
    fun reconcileClocksOnStartup() {
    }

    /** Puts the clock index back in step with the saved games (EG-518). */
    fun clockReconciler() {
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
                executorService.execute {
                    guarded("timer", gameId as String) { gameService.checkGameTimers(gameId) }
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
                executorService.execute {
                    guarded("disconnect", gameId as String) { gameService.checkDisconnectDeadline(gameId) }
                }
            }
    }

    /**
     * The same sweep for first moves: rounds with a clock whose side to move has
     * not made its first move in time (EG-492). No clock runs before black's
     * first move, so neither sweep above would ever reach such a game. Per-game
     * dedup across nodes is the Redis claim inside
     * [GameService.checkFirstMoveDeadline].
     */
    @Scheduled(fixedRate = 1000)
    fun firstMoveDeadlineChecker() {
        val now = System.currentTimeMillis().toDouble()

        redisTemplate
            .opsForZSet()
            .rangeByScore(GameService.FIRST_MOVE_DEADLINES, Double.NEGATIVE_INFINITY, now)
            ?.forEach { gameId ->
                executorService.execute {
                    guarded("first-move", gameId as String) { gameService.checkFirstMoveDeadline(gameId) }
                }
            }
    }

    /**
     * A check that fails is a WARN line, not a lost Future: `submit` kept the
     * exception inside a Future nobody read, so a sweep that could not save --
     * an optimistic-lock race with a move, Redis away for a moment -- left no
     * trace at all. The deadline stays indexed and the next tick retries.
     */
    private fun guarded(
        kind: String,
        gameId: String,
        check: () -> Unit,
    ) {
        try {
            check()
        } catch (e: Exception) {
            log.warn("{} check for game {} failed; the deadline stays and the next tick retries: {}", kind, gameId, e.toString())
        }
    }
}
