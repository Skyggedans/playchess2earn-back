package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.config.SchedulingConfig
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
     * Puts the clock index back in step with the saved games once the context
     * is up (EG-518): a running clock whose write was lost while no replica
     * was there to make it is armed again before the first tick of the sweep.
     */
    @EventListener(ApplicationReadyEvent::class)
    fun reconcileClocksOnStartup() {
        reconcileClocks()
    }

    /**
     * The same, every [CLOCK_RECONCILE_MS], on every replica. A crash between
     * a move's commit and Redis, or a Redis write that failed, otherwise left a
     * running clock with no entry at all -- a flag never settled -- or with
     * the previous move's, until the next move. One query for the running
     * clocks' ids and versions, of the same weight as the live-games count
     * (every 5 s) and the presence broadcast (every 15 s); one script call
     * per 500 of them; a database read only for the ones out of step.
     */
    @Scheduled(fixedRate = CLOCK_RECONCILE_MS, initialDelay = CLOCK_RECONCILE_MS, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
    fun clockReconciler() {
        reconcileClocks()
    }

    /**
     * Find timers whose deadline has passed via a cheap ZRANGEBYSCORE on the
     * deadline index (replaces a per-second `KEYS timers_cache*` scan that grew
     * with the number of running games and blocked Redis). Per-game dedup across
     * nodes is handled by the Redis claim inside [GameService.checkGameTimers].
     */
    @Scheduled(fixedRate = 1000, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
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
    @Scheduled(fixedRate = 1000, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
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
     * The same sweep for capture lapses in Full games (GR-PRES-17): a required
     * camera, microphone or screen down past its lapse loses the game. Its own
     * index, as the grace windows have theirs. The last look at the room that
     * [GameService.checkCaptureDeadline] takes waits on LiveKit, which is why
     * it runs on the executor, never on this scheduler's thread; per-game dedup
     * across nodes is its Redis claim.
     */
    @Scheduled(fixedRate = 1000, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
    fun captureDeadlineChecker() {
        val now = System.currentTimeMillis().toDouble()

        redisTemplate
            .opsForZSet()
            .rangeByScore(GameCaptureLapses.CAPTURE_DEADLINES, Double.NEGATIVE_INFINITY, now)
            ?.forEach { gameId ->
                executorService.execute {
                    guarded("capture", gameId as String) { gameService.checkCaptureDeadline(gameId) }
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
    @Scheduled(fixedRate = 1000, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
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

    private fun reconcileClocks() {
        try {
            gameService.reconcileClocks()
        } catch (e: Exception) {
            log.warn("Clock reconcile failed; the next tick tries again: {}", e.toString())
        }
    }

    private companion object {
        /** How often the clock index is put back in step with the saved games. */
        const val CLOCK_RECONCILE_MS = 10_000L
    }
}
