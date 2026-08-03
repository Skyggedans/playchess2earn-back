package com.playchess2earn.chess.tournament

/** What one game did to a player's running arena state. */
data class TournamentAward(
    val points: Int,
    /** Whether the doubled rate applied to this game. */
    val wasOnFire: Boolean,
    val streakWins: Int,
    val onFire: Boolean,
)

/**
 * The arena scoring rule, as the FAQ states it to players.
 *
 * > A win is worth 2 points, a draw 1, and a loss none. Win two games in a row
 * > and you start a double-point streak: from then on wins are worth 4 and
 * > draws 2, until you fail to win.
 *
 * The worked example the FAQ gives is the specification: *two wins followed by
 * a draw is 6 points — 2 + 2 + (2 × 1)*. So the streak begins **after** the
 * second consecutive win; the second win itself still scores single. Get that
 * boundary wrong by one game and every close finish pays the wrong player.
 *
 * Pure by design — this decides money, and it must be provable without a
 * database.
 */
object TournamentScoring {
    const val WIN_POINTS = 2
    const val DRAW_POINTS = 1
    const val LOSS_POINTS = 0

    /** How many consecutive wins light the multiplier. */
    const val STREAK_THRESHOLD = 2

    /**
     * Scores one finished game for one player.
     *
     * [streakWins] and [onFire] are that player's state *before* this game;
     * the returned award carries the state after it.
     */
    fun award(
        score: Double,
        streakWins: Int,
        onFire: Boolean,
    ): TournamentAward {
        val isWin = score >= 1.0
        val isDraw = score > 0.0 && score < 1.0

        val base =
            when {
                isWin -> WIN_POINTS
                isDraw -> DRAW_POINTS
                else -> LOSS_POINTS
            }

        val multiplier = if (onFire) 2 else 1
        val nextStreak = if (isWin) streakWins + 1 else 0

        return TournamentAward(
            points = base * multiplier,
            wasOnFire = onFire,
            streakWins = nextStreak,
            onFire = nextStreak >= STREAK_THRESHOLD,
        )
    }

    /**
     * The tie-break the FAQ calls "tournament performance": the strength of the
     * field a player actually beat.
     *
     * Each game contributes the opponent's seed rating shifted by how the game
     * went, so beating a strong player counts for more than beating a weak one
     * and losing to a strong one costs less than losing to a weak one. Kept as a
     * running integer sum so ranking is one indexed ORDER BY rather than a
     * replay of the pairing history on every read.
     */
    fun performanceDelta(
        opponentSeedRating: Int,
        score: Double,
    ): Long = opponentSeedRating + (PERFORMANCE_SWING * (score - 0.5)).toLong()

    private const val PERFORMANCE_SWING = 1000
}
