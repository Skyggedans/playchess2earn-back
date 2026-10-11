package com.playchess2earn.chess.shared.redis

import org.springframework.data.redis.core.RedisOperations
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.data.redis.serializer.RedisSerializer
import org.springframework.data.redis.serializer.StringRedisSerializer
import java.time.Duration

private val plain = StringRedisSerializer()

/**
 * INCRBY, then a TTL whenever the counter has none, in one call.
 *
 * `PTTL < 0` rather than "the count is the first one": a later hit leaves the
 * window where it was, and a counter that has lost its TTL anyhow gets one.
 */
private val INCREMENT_IN_WINDOW =
    RedisScript.of(
        """
        local count = redis.call('INCRBY', KEYS[1], ARGV[1])
        if redis.call('PTTL', KEYS[1]) < 0 then
            redis.call('PEXPIRE', KEYS[1], ARGV[2])
        end
        return count
        """.trimIndent(),
        Long::class.java,
    )

/**
 * Adds [by] to the counter at [key] and answers the new count; the counter
 * expires [window] after the hit that created it. Null only inside a pipeline
 * or a transaction, as INCR's own answer is.
 *
 * One Lua call, so a counter never exists without its TTL (EG-526). INCR and
 * then EXPIRE in a second call, made only on the first hit, left a counter
 * with no TTL whenever that second call never came -- a replica killed between
 * the two, a timeout, a blip -- and such a counter only grows: the action it
 * limits was refused for good. A counter stranded that way by the old code
 * needs no cleanup: its next hit gives it the window.
 *
 * The arguments go plain, whatever the template's value serializer: Jackson
 * would quote them, and INCRBY refuses the bytes (RedisEncodingTest).
 */
@Suppress("UNCHECKED_CAST")
fun RedisOperations<String, *>.incrementInWindow(
    key: String,
    window: Duration,
    by: Long = 1,
): Long? =
    execute(
        INCREMENT_IN_WINDOW,
        plain,
        plain as RedisSerializer<Long>,
        listOf(key),
        by.toString(),
        window.toMillis().toString(),
    )
