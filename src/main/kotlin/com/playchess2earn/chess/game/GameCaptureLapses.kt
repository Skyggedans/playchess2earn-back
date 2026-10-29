package com.playchess2earn.chess.game

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * The capture lapses running in Full games (GR-PRES-17, EG-639): per game,
 * which side's required capture is down and when that side loses the game for
 * it.
 *
 * Laid out as the disconnect windows are ([GamePresenceService]), so the sweep
 * reads both the same way: a hash per game holding `side -> deadline epoch ms`
 * (both seats can lapse at once), plus one ZSET of the earliest deadline per
 * game, dropped once no lapse runs there.
 *
 * A lapse keeps its first deadline. The monitor reports a seat that is still
 * down every few seconds, and a later report must not push the deadline back,
 * so arming is HSETNX. Every call sets the index entry again from the hash it
 * just wrote, so an index entry a race between two replicas got wrong is put
 * right by the next report.
 *
 * The lapses are not part of the disconnect bookkeeping, and
 * [GamePresenceService.clear] leaves them alone: `GameService` drops them
 * itself with every ending and every new round, since a lapse keyed by side
 * must not outlive the round whose seats it names (EG-501).
 */
@Component
class GameCaptureLapses(
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    /**
     * Arms [side]'s lapse in [gameId], to run out at [deadline], when none
     * runs there yet. True when this call armed it; false when one was already
     * running, whose first deadline stands.
     */
    fun arm(
        gameId: String,
        side: GameSide,
        deadline: Long,
    ): Boolean {
        val armed = redisTemplate.opsForHash<String, Any>().putIfAbsent(lapseKey(gameId), side.name, deadline.toString()) == true

        if (armed) redisTemplate.expire(lapseKey(gameId), TTL_HOURS, TimeUnit.HOURS)

        indexEarliest(gameId)

        return armed
    }

    /** Stands [side]'s lapse in [gameId] down. True when one was running. */
    @IgnorableReturnValue
    fun disarm(
        gameId: String,
        side: GameSide,
    ): Boolean {
        val removed = redisTemplate.opsForHash<String, Any>().delete(lapseKey(gameId), side.name)

        indexEarliest(gameId)

        return removed > 0
    }

    /**
     * The sides whose lapse runs in [gameId], with the epoch ms each loses the
     * game at.
     */
    fun deadlines(gameId: String): Map<GameSide, Long> =
        redisTemplate
            .opsForHash<String, Any>()
            .entries(lapseKey(gameId))
            .mapNotNull { (side, deadline) ->
                val parsed = runCatching { GameSide.valueOf(side) }.getOrNull()
                val at = (deadline as? String)?.toLongOrNull() ?: (deadline as? Number)?.toLong()

                if (parsed != null && at != null) parsed to at else null
            }.toMap()

    /** Sweeps [gameId] again at [at], for a lapse that was not due yet. */
    fun sweepAgainAt(
        gameId: String,
        at: Long,
    ) {
        redisTemplate.opsForZSet().add(CAPTURE_DEADLINES, gameId, at.toDouble())
    }

    /** Drops every lapse of [gameId] and its index entry: the round is over. */
    fun clear(gameId: String) {
        redisTemplate.delete(lapseKey(gameId))
        redisTemplate.opsForZSet().remove(CAPTURE_DEADLINES, gameId)
    }

    /**
     * Keeps the index at the game's earliest deadline, or drops the entry once
     * no lapse runs there.
     */
    private fun indexEarliest(gameId: String) {
        val earliest = deadlines(gameId).values.minOrNull()

        if (earliest == null) {
            redisTemplate.opsForZSet().remove(CAPTURE_DEADLINES, gameId)
        } else {
            redisTemplate.opsForZSet().add(CAPTURE_DEADLINES, gameId, earliest.toDouble())
        }
    }

    private fun lapseKey(gameId: String) = "$KEY_PREFIX$gameId"

    companion object {
        private const val KEY_PREFIX = "game_capture_lapse:"

        /** Safety TTL, as for a disconnect window: the index is the trigger. */
        private val TTL_HOURS = Duration.ofHours(6).toHours()

        /** ZSET of `gameId -> earliest capture deadline`, for the sweep. */
        const val CAPTURE_DEADLINES = "game_capture_deadlines"
    }
}
