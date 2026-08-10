package com.playchess2earn.chess.lobby

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.redisson.api.RLock
import org.redisson.api.RedissonClient
import org.springframework.data.redis.core.ListOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.data.redis.core.ZSetOperations.TypedTuple

/**
 * The pairing index behind "Searching for an opponent…". Everything here is
 * about not handing the same waiting player to two arrivals at once.
 */
class MatchmakingQueueServiceTest {
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val zSetOperations = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>
    private val listOperations = mock(ListOperations::class.java) as ListOperations<String, Any>
    private val redissonClient = mock(RedissonClient::class.java)
    private val lock = mock(RLock::class.java)

    private val service = MatchmakingQueueService(redisTemplate, redissonClient)

    private val pool = "CLASSIC:LIMITED:600000:1000:10:false"

    @BeforeEach
    fun setUp() {
        given(redisTemplate.opsForZSet()).willReturn(zSetOperations)
        given(redisTemplate.opsForList()).willReturn(listOperations)
        given(redissonClient.getLock(nn(ArgumentMatchers.anyString()))).willReturn(lock)
        given(lock.tryLock(anyLong(), anyLong(), nn(ArgumentMatchers.any()))).willReturn(true)
        given(lock.isHeldByCurrentThread).willReturn(true)
    }

    @Test
    fun anEmptyPoolMeansWaitingRatherThanPairing() {
        stubQueue()

        val opened =
            service.withOpenSeek(pool, rating = 1500, band = 200) { open ->
                assertThat(open).isNull()

                MatchmakingSeatOutcome(value = "s1", openedSeekId = "s1")
            }

        assertThat(opened).isEqualTo("s1")
        verify(zSetOperations).add("mm:queue:$pool", "s1", 1500.0)
    }

    @Test
    fun theNearestRatedSeekIsOfferedRatherThanTheOldestOne() {
        // A fair game, not a lottery: widen outward from the seeker's own rating.
        stubQueue("far" to 1900.0, "near" to 1520.0, "mid" to 1650.0)

        val offered =
            service.withOpenSeek(pool, rating = 1500, band = 500) { open ->
                MatchmakingSeatOutcome(value = open?.seekId)
            }

        assertThat(offered).isEqualTo("near")
    }

    @Test
    fun aSeekOutsideTheRatingBandIsNotOffered() {
        stubQueue("grandmaster" to 2400.0)

        val offered =
            service.withOpenSeek(pool, rating = 1200, band = 200) { open ->
                MatchmakingSeatOutcome(value = open?.seekId)
            }

        assertThat(offered).isNull()
    }

    @Test
    fun aRejectedCandidateIsSkippedForTheNextNearestOne() {
        // This is where "not myself" and "not the person I just declined" are
        // enforced — inside the lock, so neither check can be raced.
        stubQueue("mine" to 1500.0, "theirs" to 1560.0)

        val offered =
            service.withOpenSeek(
                pool,
                rating = 1500,
                band = 500,
                accepts = { it.seekId != "mine" },
            ) { open -> MatchmakingSeatOutcome(value = open?.seekId) }

        assertThat(offered).isEqualTo("theirs")
    }

    @Test
    fun aPairedSeekLeavesTheQueue() {
        stubQueue("s1" to 1500.0)

        service.withOpenSeek(pool, rating = 1500, band = 200) { open ->
            MatchmakingSeatOutcome(value = open?.seekId, claimedSeekId = open?.seekId)
        }

        verify(zSetOperations).remove("mm:queue:$pool", "s1")
        verify(zSetOperations, never()).add(
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.any()),
            anyDouble(),
        )
    }

    @Test
    fun aPoolItCannotLockIsTreatedAsBusyRatherThanEmpty() {
        // Pairing without the lock would risk handing one waiting player to two
        // arrivals; refusing lets the caller retry.
        given(lock.tryLock(anyLong(), anyLong(), nn(ArgumentMatchers.any()))).willReturn(false)

        val result =
            service.withOpenSeek(pool, rating = 1500, band = 200) { _ ->
                MatchmakingSeatOutcome(value = "should-not-happen")
            }

        assertThat(result).isNull()
    }

    @Test
    fun poolsAreKeptApartByTheirTerms() {
        stubQueue()

        val other = "CRAZY_HOUSE:LIMITED:180000:0:25:true"

        service.withOpenSeek(other, rating = 1500, band = 200) { _ ->
            MatchmakingSeatOutcome(value = "s9", openedSeekId = "s9")
        }

        verify(zSetOperations).add("mm:queue:$other", "s9", 1500.0)
    }

    @Test
    fun withdrawingRemovesExactlyThatSeek() {
        service.withdraw(pool, "s1")

        verify(zSetOperations).remove("mm:queue:$pool", "s1")
    }

    @Test
    fun reopeningPutsADeclinedSeekBackAtItsOwnRating() {
        service.reopen(pool, "s1", 1480)

        verify(zSetOperations).add("mm:queue:$pool", "s1", 1480.0)
    }

    @Test
    fun theAverageWaitIsMeanOfTheRecentSamples() {
        given(listOperations.range(nn(ArgumentMatchers.anyString()), anyLong(), anyLong()))
            .willReturn(listOf<Any>("10", "20", "30"))

        assertThat(service.averageWaitSeconds(pool)).isEqualTo(20)
    }

    @Test
    fun aPoolThatHasNeverPairedQuotesNoAverage() {
        // Better no figure than a fabricated one — the screen hides the line.
        given(listOperations.range(nn(ArgumentMatchers.anyString()), anyLong(), anyLong()))
            .willReturn(emptyList())

        assertThat(service.averageWaitSeconds(pool)).isNull()
    }

    @Test
    fun recordingAWaitKeepsOnlyTheMostRecentSamples() {
        service.recordWait(pool, seconds = 12, samples = 50)

        verify(listOperations).leftPush("mm:wait:$pool", "12")
        verify(listOperations).trim("mm:wait:$pool", 0, 49)
    }

    private fun stubQueue(vararg seeks: Pair<String, Double>) {
        given(zSetOperations.rangeWithScores(nn(ArgumentMatchers.anyString()), anyLong(), anyLong()))
            .willReturn(
                seeks
                    .map { (id, score) -> TypedTuple.of(id as Any, score) }
                    .toCollection(LinkedHashSet()),
            )
    }

    private fun anyLong(): Long = ArgumentMatchers.anyLong()

    private fun anyDouble(): Double = ArgumentMatchers.anyDouble()

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
