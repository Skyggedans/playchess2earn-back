package com.playchess2earn.chess.game

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.data.redis.core.RedisOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.SessionCallback
import org.springframework.data.redis.core.SetOperations
import java.util.concurrent.TimeUnit

/**
 * The headcount behind the hub's "N watching". Redis is faked with plain sets
 * so join and leave run against evolving state rather than verified calls --
 * the thing worth pinning is that a viewer counted once is subtracted once,
 * whichever way their subscription ends.
 */
class GameViewerCountServiceTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val setOps = mock(SetOperations::class.java) as SetOperations<String, Any>

    /** key -> members. */
    private val sets = mutableMapOf<String, MutableSet<Any>>()

    /** Keys the pipelined batch asked for, in the order it asked. */
    private val pipelined = mutableListOf<String>()

    private fun <T> nn(value: T?): T = value as T

    private fun service(): GameViewerCountService {
        given(redisTemplate.opsForSet()).willReturn(setOps)

        given(setOps.add(anyString(), nn(any()))).willAnswer { inv ->
            sets.getOrPut(inv.getArgument(0)) { mutableSetOf() }.add(inv.getArgument(1))
            1L
        }
        given(setOps.remove(anyString(), nn(any()))).willAnswer { inv ->
            val key = inv.getArgument<String>(0)
            val removed = sets[key]?.remove(inv.getArgument<Any>(1)) ?: false

            // An emptied set disappears in Redis; keep the fake honest about it.
            if (sets[key]?.isEmpty() == true) sets.remove(key)

            if (removed) 1L else 0L
        }
        given(setOps.members(anyString())).willAnswer { inv ->
            sets[inv.getArgument<String>(0)]?.toSet() ?: emptySet<Any>()
        }
        given(setOps.size(anyString())).willAnswer { inv ->
            pipelined.add(inv.getArgument(0))

            sets[inv.getArgument<String>(0)]?.size?.toLong() ?: 0L
        }
        given(redisTemplate.delete(anyString())).willAnswer { inv ->
            sets.remove(inv.getArgument<String>(0)) != null
        }
        given(redisTemplate.executePipelined(nn(any(SessionCallback::class.java)))).willAnswer { inv ->
            pipelined.clear()

            @Suppress("UNCHECKED_CAST")
            val callback = inv.getArgument<SessionCallback<Any?>>(0)

            callback.execute(redisTemplate as RedisOperations<Any, Any>)

            pipelined.map { key -> sets[key]?.size?.toLong() ?: 0L }
        }

        return GameViewerCountService(redisTemplate)
    }

    @Test
    fun countsEveryWatcherIncludingTheOnesWithNoAccount() {
        val service = service()

        // No principal anywhere in the call -- that is the point.
        service.join("g1", "sess-a", "sub-1")
        service.join("g1", "sess-b", "sub-1")
        service.join("g2", "sess-b", "sub-2")

        assertThat(service.count("g1")).isEqualTo(2)
        assertThat(service.count("g2")).isEqualTo(1)
    }

    @Test
    fun theSameTabWatchingTwiceIsStillOneSubscriptionEach() {
        val service = service()

        service.join("g1", "sess-a", "sub-1")
        service.join("g1", "sess-a", "sub-1")

        assertThat(service.count("g1")).isEqualTo(1)
    }

    @Test
    fun leavingOneBoardLeavesTheOthersAlone() {
        val service = service()

        service.join("g1", "sess-a", "sub-1")
        service.join("g2", "sess-a", "sub-2")

        service.leaveSubscription("sess-a", "sub-1")

        assertThat(service.count("g1")).isZero()
        assertThat(service.count("g2")).isEqualTo(1)
    }

    @Test
    fun aDroppedSocketClearsEveryBoardItWatched() {
        val service = service()

        service.join("g1", "sess-a", "sub-1")
        service.join("g2", "sess-a", "sub-2")
        service.join("g1", "sess-b", "sub-1")

        service.leaveSession("sess-a")

        assertThat(service.count("g1")).isEqualTo(1)
        assertThat(service.count("g2")).isZero()
    }

    @Test
    fun anIncompleteSubscriptionIsNotCountedAtAll() {
        val service = service()

        service.join("g1", null, "sub-1")
        service.join("g1", "sess-a", null)

        assertThat(service.count("g1")).isZero()
        verify(setOps, never()).add(anyString(), nn(any()))
    }

    @Test
    fun aBatchIsOneRoundTripAndKeepsTheBoardsInOrder() {
        val service = service()

        service.join("g1", "sess-a", "sub-1")
        service.join("g1", "sess-b", "sub-1")
        service.join("g3", "sess-c", "sub-1")

        val counts = service.counts(listOf("g1", "g2", "g3"))

        assertThat(counts).containsExactlyInAnyOrderEntriesOf(
            mapOf("g1" to 2, "g2" to 0, "g3" to 1),
        )
        // One SCARD per board, issued inside a single pipeline.
        assertThat(pipelined).containsExactly("viewers:room:g1", "viewers:room:g2", "viewers:room:g3")
        verify(redisTemplate).executePipelined(nn(any(SessionCallback::class.java)))
    }

    @Test
    fun anEmptyBatchAsksRedisNothing() {
        val service = service()

        assertThat(service.counts(emptyList())).isEmpty()
        verify(redisTemplate, never()).executePipelined(nn(any(SessionCallback::class.java)))
    }

    @Test
    fun aJoinRefreshesNoExpiry() {
        // The TTL was the safety net for a node that died without a
        // DISCONNECT, and every join refreshed it, ghosts' included (EG-504).
        // The replicas' sweep is what clears a dead node's viewers now.
        val service = service()

        service.join("g1", "sess-a", "sub-1")

        verify(redisTemplate, never()).expire(anyString(), anyLong(), nn(any(TimeUnit::class.java)))
    }
}
