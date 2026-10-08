package com.playchess2earn.chess.game

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component

/**
 * The move clocks the timer sweep finds due (EG-518): per game, a payload
 * (`timers_cache::{id}`, the side on move and when its time runs out), the
 * entry in the deadline index the sweep scans, and the version of the saved
 * game both were written from.
 */
@Component
class GameClockIndex(
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    /**
     * Arms [gameId]'s clock as the game saved at [version] has it: [side] on
     * move and out of time at [deadline], looked at by the sweep from
     * [sweepAt]. False, and nothing written, when a newer version is there.
     */
    @IgnorableReturnValue
    fun arm(
        gameId: String,
        version: Long,
        side: GameSide,
        deadline: Long,
        sweepAt: Long = deadline,
    ): Boolean = false

    /** Disarms [gameId]'s clock as of [version]: no clock runs on that game. */
    @IgnorableReturnValue
    fun disarm(
        gameId: String,
        version: Long,
    ): Boolean = false

    /**
     * Of the running clocks in [versions] (game id to the version saved), the
     * ones whose entry is missing or was written from an older version.
     */
    fun stale(versions: Map<String, Long>): Set<String> = emptySet()
}
