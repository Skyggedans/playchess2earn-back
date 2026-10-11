package com.playchess2earn.chess.shared.redis

import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.willAnswer
import org.springframework.data.redis.core.RedisOperations
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.data.redis.serializer.RedisSerializer
import java.time.Duration

/** One [incrementInWindow] call, as a mocked template received it. */
data class WindowHit(
    val key: String,
    val window: Duration,
    val by: Long,
)

/**
 * Answers [incrementInWindow] on a mocked template with what [count] makes of
 * each hit; [count] may throw, as a Redis that cannot answer does. A mock runs
 * no Lua: the window itself is WindowCounterTest's to pin, on a real Redis.
 */
fun stubWindowCounter(
    redis: RedisOperations<String, *>,
    count: (WindowHit) -> Long?,
) {
    // willAnswer-first: a second stub in a test body must not run the first.
    willAnswer {
        count(
            WindowHit(
                key = it.getArgument<List<String>>(3).single(),
                window = Duration.ofMillis(it.getArgument<String>(5).toLong()),
                by = it.getArgument<String>(4).toLong(),
            ),
        )
    }.given(redis)
        .execute(
            any<RedisScript<Long>>(),
            any<RedisSerializer<*>>(),
            any<RedisSerializer<Long>>(),
            anyList<String>(),
            anyString(),
            anyString(),
        )
}
