package com.playchess2earn.chess.puzzle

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
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.data.redis.core.ZSetOperations.TypedTuple
import java.math.BigDecimal

/**
 * Matchmaking, which had no precedent in the project — `lobby` persists rating
 * ranges and never reads them.
 */
class PuzzleQueueServiceTest {
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val zSetOperations = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>
    private val redissonClient = mock(RedissonClient::class.java)
    private val lock = mock(RLock::class.java)

    private val service = PuzzleQueueService(redisTemplate, redissonClient)

    private val stake = BigDecimal("10")

    @BeforeEach
    fun setUp() {
        given(redisTemplate.opsForZSet()).willReturn(zSetOperations)
        given(redissonClient.getLock(nn(ArgumentMatchers.anyString()))).willReturn(lock)
        given(lock.tryLock(anyLong(), anyLong(), nn(ArgumentMatchers.any()))).willReturn(true)
        given(lock.isHeldByCurrentThread).willReturn(true)
    }

    @Test
    fun anEmptyQueueMeansOpeningATableRatherThanWaitingForOne() {
        stubQueue()

        val opened =
            service.withOpenTable(PuzzleMode.DUEL, stake, rating = 1500, band = 200) { open ->
                assertThat(open).isNull()

                PuzzleSeatOutcome(value = "s1", openedSessionId = "s1")
            }

        assertThat(opened).isEqualTo("s1")
        verify(zSetOperations).add("puzzle:queue:DUEL:10", "s1", 1500.0)
    }

    @Test
    fun theNearestRatedTableIsOfferedRatherThanTheOldestOne() {
        // Widening outward from the seeker's rating is what makes a duel a fair
        // pairing rather than a lottery.
        stubQueue("far" to 1900.0, "near" to 1520.0, "mid" to 1650.0)

        val offered =
            service.withOpenTable(PuzzleMode.DUEL, stake, rating = 1500, band = 500) { open ->
                PuzzleSeatOutcome(value = open?.sessionId)
            }

        assertThat(offered).isEqualTo("near")
    }

    @Test
    fun aTableOutsideTheRatingBandIsNotOffered() {
        stubQueue("faraway" to 2400.0)

        val offered =
            service.withOpenTable(PuzzleMode.DUEL, stake, rating = 1200, band = 200) { open ->
                PuzzleSeatOutcome(value = open?.sessionId)
            }

        assertThat(offered).isNull()
    }

    @Test
    fun theTableTheCallerAskedForIsOfferedEvenWhenAnotherIsNearer() {
        // Join on a live card means that card's table. The strip can show two
        // tables at one stake, and the nearest-rated rule would seat the player
        // at the other one — somewhere they never tapped.
        stubQueue("nearer" to 1520.0, "tapped" to 1650.0)

        val offered =
            service.withOpenTable(
                PuzzleMode.DUEL,
                stake,
                rating = 1500,
                band = 500,
                preferred = "tapped",
            ) { open -> PuzzleSeatOutcome(value = open?.sessionId) }

        assertThat(offered).isEqualTo("tapped")
    }

    @Test
    fun theTableTheCallerAskedForIsNotOfferedFromOutsideTheBand() {
        // The band is the pairing's fairness rule and a tap cannot waive it.
        stubQueue("tapped" to 2400.0)

        val offered =
            service.withOpenTable(
                PuzzleMode.DUEL,
                stake,
                rating = 1200,
                band = 200,
                preferred = "tapped",
            ) { open -> PuzzleSeatOutcome(value = open?.sessionId) }

        assertThat(offered).isNull()
    }

    @Test
    fun theTableTheCallerAskedForHavingLeftTheQueueOffersNothingElse() {
        // Falling back to whatever is still open is the bug: the caller is told
        // nothing was found and re-reads the strip instead of being escrowed at
        // a table they never chose.
        stubQueue("someone-else" to 1500.0)

        val offered =
            service.withOpenTable(
                PuzzleMode.DUEL,
                stake,
                rating = 1500,
                band = 500,
                preferred = "gone",
            ) { open -> PuzzleSeatOutcome(value = open?.sessionId) }

        assertThat(offered).isNull()
    }
    @Test
    fun aFilledTableLeavesTheQueue() {
        stubQueue("s1" to 1500.0)

        service.withOpenTable(PuzzleMode.DUEL, stake, rating = 1500, band = 200) { open ->
            PuzzleSeatOutcome(value = open?.sessionId, claimedSessionId = open?.sessionId)
        }

        verify(zSetOperations).remove("puzzle:queue:DUEL:10", "s1")
        verify(zSetOperations, never()).add(
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.any()),
            anyDouble(),
        )
    }

    @Test
    fun aPartlyFilledTableStaysOpenForTheNextSeat() {
        // A race seats six; the second arrival fills a seat without starting
        // anything, so the table must go straight back into the queue.
        stubQueue("s1" to 1500.0)

        service.withOpenTable(PuzzleMode.RACE, stake, rating = 1500, band = 200) { open ->
            PuzzleSeatOutcome(value = open?.sessionId, openedSessionId = open?.sessionId)
        }

        verify(zSetOperations).add("puzzle:queue:RACE:10", "s1", 1500.0)
    }

    @Test
    fun aQueueItCannotLockIsTreatedAsBusyRatherThanEmpty() {
        // Proceeding without the lock would risk seating two players into the
        // same last seat; refusing lets the caller retry.
        given(lock.tryLock(anyLong(), anyLong(), nn(ArgumentMatchers.any()))).willReturn(false)

        val result =
            service.withOpenTable(PuzzleMode.DUEL, stake, rating = 1500, band = 200) { _ ->
                PuzzleSeatOutcome(value = "should-not-happen")
            }

        assertThat(result).isNull()
    }

    @Test
    fun queuesAreKeptApartByModeAndStake() {
        stubQueue()

        service.withOpenTable(PuzzleMode.RACE, BigDecimal("25"), rating = 1500, band = 200) { _ ->
            PuzzleSeatOutcome(value = "s9", openedSessionId = "s9")
        }

        verify(zSetOperations).add("puzzle:queue:RACE:25", "s9", 1500.0)
    }

    @Test
    fun withdrawingRemovesExactlyThatTable() {
        service.withdraw(PuzzleMode.DUEL, stake, "s1")

        verify(zSetOperations).remove("puzzle:queue:DUEL:10", "s1")
    }

    private fun stubQueue(vararg tables: Pair<String, Double>) {
        given(zSetOperations.rangeWithScores(nn(ArgumentMatchers.anyString()), anyLong(), anyLong()))
            .willReturn(
                tables
                    .map { (id, score) -> TypedTuple.of(id as Any, score) }
                    .toCollection(LinkedHashSet()),
            )
    }

    private fun anyLong(): Long = ArgumentMatchers.anyLong()

    private fun anyDouble(): Double = ArgumentMatchers.anyDouble()

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
