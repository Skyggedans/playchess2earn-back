package com.playchess2earn.chess.bot

import com.playchess2earn.chess.shared.chess.GameTimeLimit
import kotlin.random.Random

/**
 * How long a bot waits before its move (EG-882): a pause that looks like
 * thought, scaled to the clock, and never what flags it.
 *
 * Deterministic in its seed — the game, round and ply — so every replica that
 * looks at a turn agrees when it falls due. The engine's own search time comes
 * on top, which is why each level's movetime is short.
 */
object BotThinkTime {
    /** Below this a bot moves at once. */
    private const val PANIC_MS = 5_000

    /** Below this a bot barely pauses. */
    private const val LOW_MS = 15_000

    private const val LOW_PAUSE_MS = 300.0
    private const val OPENING_PLIES = 2
    private const val OPENING_MIN_MS = 300.0
    private const val OPENING_SPREAD_MS = 1_500.0
    private const val UNTIMED_MIN_MS = 1_000.0
    private const val UNTIMED_SPREAD_MS = 3_000.0

    /** The share of the clock one move may take: a fortieth. */
    private const val MOVES_LEFT = 40

    private const val INCREMENT_SHARE = 0.6
    private const val MIN_FACTOR = 0.4
    private const val FACTOR_SPREAD = 1.0
    private const val FLOOR_MS = 200L
    private const val CEILING_MS = 15_000L

    /**
     * The pause before ply [ply] (1-based within its round) for a bot with
     * [clockMs] left and [incrementMs] a move — or [timeLimit] UNLIMITED, a
     * board with no clock, which gets a few seconds.
     */
    fun delayMs(
        timeLimit: GameTimeLimit,
        clockMs: Int?,
        incrementMs: Int,
        ply: Int,
        seed: Long,
    ): Long {
        val chance = Random(seed).nextDouble()

        if (timeLimit == GameTimeLimit.UNLIMITED || clockMs == null) {
            return (UNTIMED_MIN_MS + chance * UNTIMED_SPREAD_MS).toLong()
        }

        // The first move of each side is on a deadline of its own.
        return when {
            clockMs < PANIC_MS -> 0L
            clockMs < LOW_MS -> (chance * LOW_PAUSE_MS).toLong()
            ply <= OPENING_PLIES -> (OPENING_MIN_MS + chance * OPENING_SPREAD_MS).toLong()
            else -> thought(clockMs, incrementMs, chance)
        }
    }

    /** A fortieth of the clock and most of the increment, more or less. */
    private fun thought(
        clockMs: Int,
        incrementMs: Int,
        chance: Double,
    ): Long {
        val budget = clockMs.toDouble() / MOVES_LEFT + incrementMs * INCREMENT_SHARE

        return (budget * (MIN_FACTOR + chance * FACTOR_SPREAD)).toLong().coerceIn(FLOOR_MS, CEILING_MS)
    }
}
