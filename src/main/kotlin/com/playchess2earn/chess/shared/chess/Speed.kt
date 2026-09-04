package com.playchess2earn.chess.shared.chess


/**
 * Time-control bucket a game falls into, derived from its base time and
 * increment (see [SpeedClassifier]). Each (variant, speed) pair is an
 * independent rating ladder.
 */
enum class Speed(
    val minEstimatedMs: Int,
    val maxEstimatedMs: Int,
) {
    BULLET(0, 180_000),
    BLITZ(180_000, 480_000),
    RAPID(480_000, 1_500_000),
    CLASSICAL(1_500_000, Int.MAX_VALUE),

    /**
     * Not a duration bucket: an unlimited game has no estimated length at all,
     * and is recognised by its [GameTimeLimit] instead. The bounds are here only
     * so the enum stays uniform; nothing should range-match on them.
     */
    CORRESPONDENCE(0, 0),
}

/** A rating bucket: one independent Glicko-2 ladder per (variant, speed). */
data class GameCategory(val variant: GameVariant, val speed: Speed)
