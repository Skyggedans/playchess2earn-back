package com.playchess2earn.chess.game

import com.playchess2earn.chess.RedisTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * The capture lapses the sweep finds due (GR-PRES-17), laid out as the
 * disconnect windows are: one hash per game holding each lapsed side's
 * deadline, and one index of the earliest deadline per game.
 *
 * Against a real Redis, through the application's template, so the test sees
 * the bytes production writes and the HSETNX that keeps a lapse's first
 * deadline.
 */
class GameCaptureLapsesTest : RedisTest() {
    private val lapses = GameCaptureLapses(redisTemplate)

    private fun indexed(gameId: String): Double? = redisTemplate.opsForZSet().score(GameCaptureLapses.CAPTURE_DEADLINES, gameId)

    @Test
    fun `a lapse arms once and keeps its first deadline`() {
        assertThat(lapses.arm("g1", GameSide.WHITE, 1_000)).isTrue()
        assertThat(lapses.arm("g1", GameSide.WHITE, 2_000)).isFalse()

        assertThat(lapses.deadlines("g1")).isEqualTo(mapOf(GameSide.WHITE to 1_000L))
        assertThat(indexed("g1")).isEqualTo(1_000.0)
    }

    @Test
    fun `the sweep index holds the earlier of two lapses`() {
        lapses.arm("g1", GameSide.WHITE, 2_000)
        lapses.arm("g1", GameSide.BLACK, 1_000)

        assertThat(lapses.deadlines("g1")).isEqualTo(mapOf(GameSide.WHITE to 2_000L, GameSide.BLACK to 1_000L))
        assertThat(indexed("g1")).isEqualTo(1_000.0)
    }

    @Test
    fun `a lapse stood down leaves the index when it was the last`() {
        lapses.arm("g1", GameSide.WHITE, 1_000)

        assertThat(lapses.disarm("g1", GameSide.WHITE)).isTrue()

        assertThat(lapses.deadlines("g1")).isEmpty()
        assertThat(indexed("g1")).isNull()
        assertThat(lapses.disarm("g1", GameSide.WHITE)).isFalse()
    }

    @Test
    fun `a lapse stood down hands the index to the one still running`() {
        lapses.arm("g1", GameSide.WHITE, 1_000)
        lapses.arm("g1", GameSide.BLACK, 2_000)

        lapses.disarm("g1", GameSide.WHITE)

        assertThat(lapses.deadlines("g1")).isEqualTo(mapOf(GameSide.BLACK to 2_000L))
        assertThat(indexed("g1")).isEqualTo(2_000.0)
    }

    @Test
    fun `clearing a game drops both lapses and its index entry`() {
        lapses.arm("g1", GameSide.WHITE, 1_000)
        lapses.arm("g1", GameSide.BLACK, 2_000)
        lapses.arm("g2", GameSide.WHITE, 3_000)

        lapses.clear("g1")

        assertThat(lapses.deadlines("g1")).isEmpty()
        assertThat(indexed("g1")).isNull()
        assertThat(lapses.deadlines("g2")).isEqualTo(mapOf(GameSide.WHITE to 3_000L))
        assertThat(indexed("g2")).isEqualTo(3_000.0)
    }

    @Test
    fun `the sweep is told to come back later`() {
        lapses.arm("g1", GameSide.WHITE, 1_000)

        lapses.sweepAgainAt("g1", 1_500)

        assertThat(indexed("g1")).isEqualTo(1_500.0)
    }

    @Test
    fun `a lapse nothing ever clears expires on its own`() {
        lapses.arm("g1", GameSide.WHITE, 1_000)

        assertThat(redisTemplate.getExpire("game_capture_lapse:g1", TimeUnit.SECONDS))
            .isBetween(1L, Duration.ofHours(6).toSeconds())
    }
}
