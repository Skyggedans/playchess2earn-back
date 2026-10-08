package com.playchess2earn.chess.game

import com.playchess2earn.chess.RedisTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The clock the timer sweep finds due, as Redis holds it (EG-518).
 *
 * Its two halves, the payload and the index entry, used to be written apart:
 * the payload through the transaction-aware cache, at the commit, and the
 * entry at once, inside the transaction -- so a command that rolled back left
 * an entry the saved game never had. And nothing kept an older write from
 * landing over a newer one: a boot re-indexing from payloads, a move's write
 * that ran late. Both halves are now written in one script, from one version
 * of the saved game, and only over an older one.
 */
class GameClockIndexTest : RedisTest() {
    private val index = GameClockIndex(redisTemplate)

    // ---- what it writes -------------------------------------------------------------

    @Test
    fun `an armed clock is a payload the cache reads and an entry the sweep finds`() {
        assertThat(index.arm(GAME, version = 7, side = GameSide.BLACK, deadline = DEADLINE)).isTrue()

        // The previous build reads the payload through the cache during a
        // rolling deploy, and drops an entry whose payload it cannot read.
        assertThat(payload()).isEqualTo(GameTimers(GameSide.BLACK, DEADLINE))
        // The sweep's scan reads the members through the template.
        assertThat(redisTemplate.opsForZSet().rangeByScore(GameService.TIMER_DEADLINES, 0.0, DEADLINE.toDouble()))
            .containsExactly(GAME)
        assertThat(score()).isEqualTo(DEADLINE.toDouble())
    }

    @Test
    fun `the sweep may look later than the deadline - the wall's time on top - and the payload keeps the deadline`() {
        // EG-505: a stored deadline is never extended, or the wall would be
        // counted twice by whoever derives it again.
        index.arm(GAME, version = 7, side = GameSide.WHITE, deadline = DEADLINE, sweepAt = DEADLINE + 25_000)

        assertThat(score()).isEqualTo((DEADLINE + 25_000).toDouble())
        assertThat(payload()).isEqualTo(GameTimers(GameSide.WHITE, DEADLINE))
    }

    @Test
    fun `an entry the script wrote is one the template removes, as the end of a round removes it`() {
        index.arm(GAME, version = 7, side = GameSide.WHITE, deadline = DEADLINE)
        assertThat(score()).isNotNull()

        redisTemplate.opsForZSet().remove(GameService.TIMER_DEADLINES, GAME)

        assertThat(score()).isNull()
    }

    @Test
    fun `the payload and the version expire after a day, as the payload always did`() {
        index.arm(GAME, version = 7, side = GameSide.WHITE, deadline = DEADLINE)

        assertThat(redisTemplate.getExpire("timers_cache::$GAME", TimeUnit.SECONDS)).isBetween(86_000L, 86_400L)
        assertThat(redisTemplate.getExpire("timers_version::$GAME", TimeUnit.SECONDS)).isBetween(86_000L, 86_400L)
    }

    // ---- the version ------------------------------------------------------------------

    @Test
    fun `an older version writes nothing, neither half`() {
        // Black's reply (version 8) armed white's clock; the write of white's
        // move (version 7) ran late and lands after it.
        index.arm(GAME, version = 8, side = GameSide.WHITE, deadline = DEADLINE + 9_000)

        assertThat(index.arm(GAME, version = 7, side = GameSide.BLACK, deadline = DEADLINE)).isFalse()

        assertThat(payload()).isEqualTo(GameTimers(GameSide.WHITE, DEADLINE + 9_000))
        assertThat(score()).isEqualTo((DEADLINE + 9_000).toDouble())
    }

    @Test
    fun `a newer version replaces both halves`() {
        index.arm(GAME, version = 7, side = GameSide.BLACK, deadline = DEADLINE)

        assertThat(index.arm(GAME, version = 8, side = GameSide.WHITE, deadline = DEADLINE + 9_000)).isTrue()

        assertThat(payload()).isEqualTo(GameTimers(GameSide.WHITE, DEADLINE + 9_000))
        assertThat(score()).isEqualTo((DEADLINE + 9_000).toDouble())
    }

    @Test
    fun `the same version writes again - it is the same saved game`() {
        // The sweep re-arms from the row it loaded: same version, looked at
        // later because of the wall.
        index.arm(GAME, version = 7, side = GameSide.BLACK, deadline = DEADLINE)

        assertThat(index.arm(GAME, version = 7, side = GameSide.BLACK, deadline = DEADLINE, sweepAt = DEADLINE + 5_000)).isTrue()

        assertThat(score()).isEqualTo((DEADLINE + 5_000).toDouble())
    }

    @Test
    fun `a clock the previous build armed, with no version, is replaced`() {
        RedisTest.cacheManager.getCache("timers_cache")!!.put(GAME, GameTimers(GameSide.WHITE, DEADLINE - 50_000))
        redisTemplate.opsForZSet().add(GameService.TIMER_DEADLINES, GAME, (DEADLINE - 50_000).toDouble())

        assertThat(index.arm(GAME, version = 3, side = GameSide.BLACK, deadline = DEADLINE)).isTrue()

        assertThat(payload()).isEqualTo(GameTimers(GameSide.BLACK, DEADLINE))
        assertThat(score()).isEqualTo(DEADLINE.toDouble())
    }

    @Test
    fun `a disarmed clock is gone from both halves, and an older write cannot bring it back`() {
        index.arm(GAME, version = 7, side = GameSide.WHITE, deadline = DEADLINE)

        // The round ended (version 8); the arm of version 7 ran late.
        assertThat(index.disarm(GAME, version = 8)).isTrue()
        assertThat(index.arm(GAME, version = 7, side = GameSide.WHITE, deadline = DEADLINE)).isFalse()

        assertThat(payload()).isNull()
        assertThat(score()).isNull()

        // The next round's clock is newer still.
        assertThat(index.arm(GAME, version = 11, side = GameSide.WHITE, deadline = DEADLINE + 60_000)).isTrue()
        assertThat(score()).isEqualTo((DEADLINE + 60_000).toDouble())
    }

    @Test
    fun `a disarm older than the clock leaves it running`() {
        index.arm(GAME, version = 8, side = GameSide.WHITE, deadline = DEADLINE)

        assertThat(index.disarm(GAME, version = 7)).isFalse()

        assertThat(payload()).isEqualTo(GameTimers(GameSide.WHITE, DEADLINE))
        assertThat(score()).isEqualTo(DEADLINE.toDouble())
    }

    // ---- what is out of step with the saved games ----------------------------------

    @Test
    fun `stale names the running clocks whose entry is missing or older than the saved game`() {
        index.arm("current", version = 7, side = GameSide.WHITE, deadline = DEADLINE)
        index.arm("behind", version = 5, side = GameSide.WHITE, deadline = DEADLINE)
        index.arm("lost", version = 4, side = GameSide.WHITE, deadline = DEADLINE)
        redisTemplate.opsForZSet().remove(GameService.TIMER_DEADLINES, "lost")
        RedisTest.cacheManager.getCache("timers_cache")!!.put("legacy", GameTimers(GameSide.WHITE, DEADLINE))
        redisTemplate.opsForZSet().add(GameService.TIMER_DEADLINES, "legacy", DEADLINE.toDouble())

        val stale =
            index.stale(
                mapOf(
                    "current" to 7L,
                    "behind" to 6L,
                    "lost" to 4L,
                    "legacy" to 2L,
                    "never" to 3L,
                ),
            )

        assertThat(stale).containsExactlyInAnyOrder("behind", "lost", "legacy", "never")
    }

    @Test
    fun `no running clocks, no question to Redis`() {
        val roundTrips = AtomicInteger()

        assertThat(GameClockIndex(RedisTest.countingTemplate(roundTrips)).stale(emptyMap())).isEmpty()
        assertThat(roundTrips.get()).isZero()
    }

    @Test
    fun `many running clocks are one question per batch, not one per game`() {
        val roundTrips = AtomicInteger()
        val versions = (1..1_200).associate { "g$it" to 1L }

        assertThat(GameClockIndex(RedisTest.countingTemplate(roundTrips)).stale(versions)).hasSize(1_200)
        assertThat(roundTrips.get()).isEqualTo(3)
    }

    private fun payload(): GameTimers? = RedisTest.cacheManager.getCache("timers_cache")!!.get(GAME, GameTimers::class.java)

    private fun score(): Double? = redisTemplate.opsForZSet().score(GameService.TIMER_DEADLINES, GAME)

    private companion object {
        const val GAME = "g1"
        const val DEADLINE = 1_790_000_180_000L
    }
}
