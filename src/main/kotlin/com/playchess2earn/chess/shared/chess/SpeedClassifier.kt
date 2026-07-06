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

        val baseSeconds = baseMs / 1000.0
        val incrementSeconds = incrementMs / 1000.0
        val estimated = baseSeconds + 40.0 * incrementSeconds

        return when {
            estimated < 180 -> Speed.BULLET
            estimated < 480 -> Speed.BLITZ
            estimated < 1500 -> Speed.RAPID
            else -> Speed.CLASSICAL
        }
    }

    fun categoryOf(
        variant: GameVariant,
        timeLimit: GameTimeLimit,
        baseMs: Int,
        incrementMs: Int,
    ): GameCategory = GameCategory(variant, classify(timeLimit, baseMs, incrementMs))
}
