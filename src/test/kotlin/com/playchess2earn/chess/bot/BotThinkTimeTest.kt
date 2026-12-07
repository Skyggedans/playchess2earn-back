package com.playchess2earn.chess.bot

import com.playchess2earn.chess.shared.chess.GameTimeLimit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * How long a bot waits before it moves (EG-882): a human-looking pause scaled
 * to the clock, which must never be what flags it. Deterministic in its seed,
 * so every replica that looks at a turn agrees when it falls due.
 */
class BotThinkTimeTest {
    private val seeds = (1L..200L)

    @Test
    fun `a pause is a small share of the clock and the increment`() {
        seeds.forEach { seed ->
            val pause = BotThinkTime.delayMs(GameTimeLimit.LIMITED, clockMs = 180_000, incrementMs = 2_000, ply = 20, seed = seed)

            assertThat(pause).isBetween(200L, 180_000L / 20 + 2_000L)
        }
    }

    @Test
    fun `the pauses vary from move to move`() {
        val pauses = seeds.map { BotThinkTime.delayMs(GameTimeLimit.LIMITED, clockMs = 300_000, incrementMs = 3_000, ply = 20, seed = it) }

        assertThat(pauses.toSet().size).isGreaterThan(20)
    }

    @Test
    fun `a bot short of time hardly pauses at all`() {
        seeds.forEach { seed ->
            assertThat(BotThinkTime.delayMs(GameTimeLimit.LIMITED, clockMs = 12_000, incrementMs = 0, ply = 60, seed = seed))
                .isLessThanOrEqualTo(300L)
            assertThat(BotThinkTime.delayMs(GameTimeLimit.LIMITED, clockMs = 3_000, incrementMs = 2_000, ply = 60, seed = seed))
                .isZero()
        }
    }

    @Test
    fun `the first moves come quickly, well inside the first-move window`() {
        seeds.forEach { seed ->
            assertThat(BotThinkTime.delayMs(GameTimeLimit.LIMITED, clockMs = 600_000, incrementMs = 5_000, ply = 1, seed = seed))
                .isLessThanOrEqualTo(2_000L)
        }
    }

    @Test
    fun `an untimed game gets a few seconds`() {
        seeds.forEach { seed ->
            assertThat(BotThinkTime.delayMs(GameTimeLimit.UNLIMITED, clockMs = null, incrementMs = 0, ply = 20, seed = seed))
                .isBetween(1_000L, 4_000L)
        }
    }

    @Test
    fun `one turn has one pause, whoever asks`() {
        val first = BotThinkTime.delayMs(GameTimeLimit.LIMITED, clockMs = 300_000, incrementMs = 3_000, ply = 20, seed = 42)
        val again = BotThinkTime.delayMs(GameTimeLimit.LIMITED, clockMs = 300_000, incrementMs = 3_000, ply = 20, seed = 42)

        assertThat(again).isEqualTo(first)
    }
}
