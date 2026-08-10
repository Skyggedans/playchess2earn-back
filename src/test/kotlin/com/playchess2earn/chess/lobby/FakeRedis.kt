package com.playchess2earn.chess.lobby

import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willAnswer
import org.mockito.Mockito.mock
import org.springframework.data.redis.core.ListOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.data.redis.core.ZSetOperations.TypedTuple
import java.time.Duration

/**
 * An in-memory stand-in for the bits of [RedisTemplate] matchmaking uses.
 *
 * Matchmaking is a state machine whose whole state lives in Redis, so a test
 * that stubs each read individually ends up asserting its own stubs. This keeps
 * the real [MatchmakingQueueService] and [MatchmakingStore] in play and swaps
 * only the server, which is what makes "two seekers meet" something the test can
 * actually observe rather than arrange.
 *
 * TTLs are ignored on purpose — nothing here is asserted about expiry, and the
 * one deadline that matters is a score in a sorted set, not a key TTL.
 */
class FakeRedis {
    private val values = mutableMapOf<String, Any>()
    private val zsets = mutableMapOf<String, MutableMap<String, Double>>()
    private val lists = mutableMapOf<String, MutableList<Any>>()

    @Suppress("UNCHECKED_CAST")
    val template: RedisTemplate<String, Any> = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOps: ValueOperations<String, Any> =
        mock(ValueOperations::class.java) as ValueOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSetOps: ZSetOperations<String, Any> = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val listOps: ListOperations<String, Any> = mock(ListOperations::class.java) as ListOperations<String, Any>

    init {
        given(template.opsForValue()).willReturn(valueOps)
        given(template.opsForZSet()).willReturn(zSetOps)
        given(template.opsForList()).willReturn(listOps)

        given(template.delete(anyKey())).willAnswer { values.remove(it.key()) != null }
        given(template.hasKey(anyKey())).willAnswer { values.containsKey(it.key()) }
        given(template.expire(anyKey(), anyLong(), nn(ArgumentMatchers.any()))).willReturn(true)

        given(valueOps.get(anyKey())).willAnswer { values[it.key()] }

        // `set` returns void, so it is stubbed the other way round.
        willAnswer { values[it.key()] = it.getArgument(1) }
            .given(valueOps)
            .set(anyKey(), nn(ArgumentMatchers.any()))
        willAnswer { values[it.key()] = it.getArgument(1) }
            .given(valueOps)
            .set(anyKey(), nn(ArgumentMatchers.any()), anyDuration())

        given(valueOps.setIfAbsent(anyKey(), nn(ArgumentMatchers.any()), anyDuration()))
            .willAnswer { values.putIfAbsent(it.key(), it.getArgument(1)) == null }

        given(zSetOps.add(anyKey(), nn(ArgumentMatchers.any()), anyDouble())).willAnswer {
            zsets.getOrPut(it.key()) { mutableMapOf() }[it.getArgument<Any>(1).toString()] = it.getArgument(2)

            true
        }
        given(zSetOps.remove(anyKey(), nn(ArgumentMatchers.any()))).willAnswer {
            if (zsets[it.key()]?.remove(it.getArgument<Any>(1).toString()) != null) 1L else 0L
        }
        given(zSetOps.size(anyKey())).willAnswer { (zsets[it.key()]?.size ?: 0).toLong() }
        given(zSetOps.rangeWithScores(anyKey(), anyLong(), anyLong())).willAnswer { invocation ->
            zsets[invocation.key()]
                .orEmpty()
                .entries
                .sortedBy { it.value }
                .map { TypedTuple.of(it.key as Any, it.value) }
                .toCollection(LinkedHashSet())
        }
        given(zSetOps.rangeByScore(anyKey(), anyDouble(), anyDouble())).willAnswer { invocation ->
            val min = invocation.getArgument<Double>(1)
            val max = invocation.getArgument<Double>(2)

            zsets[invocation.key()]
                .orEmpty()
                .entries
                .filter { it.value in min..max }
                .sortedBy { it.value }
                .map { it.key as Any }
                .toCollection(LinkedHashSet())
        }

        given(listOps.leftPush(anyKey(), nn(ArgumentMatchers.any()))).willAnswer {
            val list = lists.getOrPut(it.key()) { mutableListOf() }

            list.add(0, it.getArgument(1))

            list.size.toLong()
        }
        given(listOps.range(anyKey(), anyLong(), anyLong())).willAnswer { lists[it.key()].orEmpty().toList() }

        willAnswer { invocation ->
            val list = lists[invocation.key()] ?: return@willAnswer Unit
            val end = (invocation.getArgument<Long>(2).toInt() + 1).coerceAtMost(list.size)

            lists[invocation.key()] = list.subList(invocation.getArgument<Long>(1).toInt(), end).toMutableList()
        }.given(listOps).trim(anyKey(), anyLong(), anyLong())
    }

    private fun org.mockito.invocation.InvocationOnMock.key(): String = getArgument(0)

    private fun anyKey(): String = nn(ArgumentMatchers.anyString())

    private fun anyLong(): Long = ArgumentMatchers.anyLong()

    private fun anyDouble(): Double = ArgumentMatchers.anyDouble()

    /** Explicit, because `ValueOperations.set` is overloaded on its timeout. */
    private fun anyDuration(): Duration = nn(ArgumentMatchers.any(Duration::class.java))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
