package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.replica.runScript
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.data.redis.serializer.RedisSerializer
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * The move clocks the timer sweep finds due (EG-518): per game, a payload
 * (`timers_cache::{id}`, the side on move and when its time runs out), the
 * entry in the deadline index the sweep scans, and the version of the saved
 * game both were written from.
 *
 * The halves used to be written apart -- the payload through the
 * transaction-aware cache at the commit, the entry at once inside the
 * transaction -- so a command that rolled back left an entry the saved game
 * never had, and nothing kept an older write from landing over a newer one.
 * Here every write is one script: both halves, from one version of the saved
 * game, and only when no newer version is recorded. The same version writes
 * again: it is the same saved game.
 *
 * The payload keeps the bytes the cache wrote, so the previous build, which
 * reads it through the cache and drops an entry whose payload it cannot read,
 * keeps working through a rolling deploy. The version sits in its own key for
 * the same reason: that build's reader refuses a field it does not know.
 */
@Component
class GameClockIndex(
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    // Read when first written through, not when built: a template the tests
    // mock has none.
    @Suppress("UNCHECKED_CAST")
    private val json by lazy { redisTemplate.valueSerializer as RedisSerializer<Any> }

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
    ): Boolean =
        redisTemplate.runScript(
            ARM,
            keys(gameId),
            version.toString(),
            member(gameId),
            sweepAt.toString(),
            String(json.serialize(GameTimers(side, deadline))!!, Charsets.UTF_8),
            TTL_SECONDS,
        ) == 1L

    /**
     * Disarms [gameId]'s clock as of [version]: no clock runs on that game.
     * The version stays behind, so a write from before it cannot arm the
     * clock again.
     */
    @IgnorableReturnValue
    fun disarm(
        gameId: String,
        version: Long,
    ): Boolean = redisTemplate.runScript(DISARM, keys(gameId), version.toString(), member(gameId), TTL_SECONDS) == 1L

    /**
     * Of the running clocks in [versions] (game id to the version saved), the
     * ones whose entry is missing or was written from an older version: a
     * write lost to a crash between the commit and Redis, a failed one, one
     * the previous build made, or an entry something removed since.
     */
    fun stale(versions: Map<String, Long>): Set<String> =
        versions.entries
            .chunked(STALE_BATCH)
            .flatMap { batch ->
                redisTemplate
                    .runScript(
                        STALE,
                        listOf(GameService.TIMER_DEADLINES) + batch.map { versionKey(it.key) },
                        *(batch.map { member(it.key) } + batch.map { it.value.toString() }).toTypedArray(),
                    ).orEmpty()
                    .map { batch[it.toString().toInt() - 1].key }
            }.toSet()

    /** The payload, the version and the index, in the order the scripts take them. */
    private fun keys(gameId: String) = listOf("$PAYLOAD_PREFIX$gameId", versionKey(gameId), GameService.TIMER_DEADLINES)

    private fun versionKey(gameId: String) = "$VERSION_PREFIX$gameId"

    /** A member as the template writes and reads it: JSON, quotes included (RedisEncodingTest). */
    private fun member(gameId: String) = String(json.serialize(gameId)!!, Charsets.UTF_8)

    private companion object {
        /** Where the cache keeps the payload: its name, `::`, the game's id. */
        const val PAYLOAD_PREFIX = "timers_cache::"

        const val VERSION_PREFIX = "timers_version::"

        /** A long safety TTL, as the payload always had: the index is the trigger. */
        val TTL_SECONDS = Duration.ofDays(1).toSeconds().toString()

        /** Running clocks asked about per script call. */
        const val STALE_BATCH = 500

        /** KEYS payload, version, index; ARGV version, member, score, payload, ttl s. 1 written, 0 refused. */
        val ARM =
            RedisScript.of(
                """
                local stored = tonumber(redis.call('GET', KEYS[2]))
                if stored and stored > tonumber(ARGV[1]) then return 0 end
                redis.call('SET', KEYS[1], ARGV[4], 'EX', ARGV[5])
                redis.call('SET', KEYS[2], ARGV[1], 'EX', ARGV[5])
                redis.call('ZADD', KEYS[3], ARGV[3], ARGV[2])
                return 1
                """.trimIndent(),
                Long::class.java,
            )

        /** KEYS payload, version, index; ARGV version, member, ttl s. 1 written, 0 refused. */
        val DISARM =
            RedisScript.of(
                """
                local stored = tonumber(redis.call('GET', KEYS[2]))
                if stored and stored > tonumber(ARGV[1]) then return 0 end
                redis.call('DEL', KEYS[1])
                redis.call('SET', KEYS[2], ARGV[1], 'EX', ARGV[3])
                redis.call('ZREM', KEYS[3], ARGV[2])
                return 1
                """.trimIndent(),
                Long::class.java,
            )

        /**
         * KEYS index, then each game's version key; ARGV each game's member,
         * then each one's saved version. Returns the 1-based positions of the
         * stale ones.
         */
        val STALE =
            RedisScript.of(
                """
                local n = #ARGV / 2
                local stale = {}
                for i = 1, n do
                  local stored = tonumber(redis.call('GET', KEYS[i + 1]))
                  if not stored or stored < tonumber(ARGV[n + i]) or not redis.call('ZSCORE', KEYS[1], ARGV[i]) then
                    table.insert(stale, i)
                  end
                end
                return stale
                """.trimIndent(),
                List::class.java,
            )
    }
}
