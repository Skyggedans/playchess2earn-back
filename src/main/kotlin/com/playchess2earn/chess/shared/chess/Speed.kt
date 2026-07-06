package com.playchess2earn.chess.shared.chess


/**
 * Time-control bucket a game falls into, derived from its base time and
 * increment (see [SpeedClassifier]). Each (variant, speed) pair is an
 * independent rating ladder.
 */
enum class Speed {
    BULLET,
    BLITZ,
    RAPID,
    CLASSICAL,
    CORRESPONDENCE,
}

/** A rating bucket: one independent Glicko-2 ladder per (variant, speed). */
data class GameCategory(val variant: GameVariant, val speed: Speed)
