package com.playchess2earn.chess.shared.chess


/**
 * Lichess-style speed bucketing by estimated game duration.
 *
 * [baseMs] and [incrementMs] are MILLISECONDS (the units stored in
 * `LobbyGame.time` / `LobbyGame.timeIncrement`, matching how the client
 * serializes Durations onto the wire). Estimated duration in seconds is
 * `base + 40 * increment`; thresholds mirror the frontend `GameSpeedClass`.
 */
object SpeedClassifier {
    fun classify(timeLimit: GameTimeLimit, baseMs: Int, incrementMs: Int): Speed {
        if (timeLimit == GameTimeLimit.UNLIMITED) {
            return Speed.CORRESPONDENCE
        }

        // The bounds live on the enum so the lobby's speed filter can range-match
        // in SQL against exactly the buckets this function hands out.
        val estimatedMs = baseMs + 40 * incrementMs

        return Speed.entries.first { it != Speed.CORRESPONDENCE && estimatedMs < it.maxEstimatedMs }
    }

    fun categoryOf(
        variant: GameVariant,
        timeLimit: GameTimeLimit,
        baseMs: Int,
        incrementMs: Int,
    ): GameCategory = GameCategory(variant, classify(timeLimit, baseMs, incrementMs))
}
