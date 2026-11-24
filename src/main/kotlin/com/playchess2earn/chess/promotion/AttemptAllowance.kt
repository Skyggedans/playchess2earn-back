package com.playchess2earn.chess.promotion

/** How many pawns a player has, and whether they may start one now. */
data class PawnAllowance(
    val earned: Int,
    val used: Int,
    val startedToday: Int,
    val dailyCap: Int?,
    /** Counted rounds still to play for the next extra pawn; null when no more can be earned. */
    val gamesToNextPawn: Int?,
) {
    val available: Int get() = (earned - used).coerceAtLeast(0)

    val isDailyCapReached: Boolean get() = dailyCap != null && startedToday >= dailyCap

    val canStart: Boolean get() = available > 0 && !isDailyCapReached
}

/** Applies an [AttemptsRule] to a player's progress. Pure. */
object AttemptAllowance {
    fun of(
        rule: AttemptsRule,
        progress: EligibilityProgress,
        used: Int,
        startedToday: Int,
    ): PawnAllowance {
        val earned = earned(rule, progress)

        return PawnAllowance(
            earned = earned,
            used = used,
            startedToday = startedToday,
            dailyCap = rule.dailyCap,
            gamesToNextPawn = gamesToNextPawn(rule, progress, earned),
        )
    }

    private fun earned(
        rule: AttemptsRule,
        progress: EligibilityProgress,
    ): Int {
        if (!progress.isEligible) return 0

        val extra =
            if (rule.extraEveryGames > 0) {
                (progress.counted - progress.required) / rule.extraEveryGames * rule.extraPawns
            } else {
                0
            }
        val total = rule.pawnsOnEligibility + extra

        return rule.campaignCap?.let { total.coerceAtMost(it) } ?: total
    }

    private fun gamesToNextPawn(
        rule: AttemptsRule,
        progress: EligibilityProgress,
        earned: Int,
    ): Int? {
        if (rule.campaignCap != null && earned >= rule.campaignCap) return null

        if (progress.counted < progress.required) return progress.required - progress.counted

        // Eligible on the count but short of distinct opponents: no game count
        // alone says when the first pawn comes.
        if (!progress.isEligible) return null

        if (rule.extraEveryGames <= 0 || rule.extraPawns <= 0) return null

        val beyond = progress.counted - progress.required

        return rule.extraEveryGames - beyond % rule.extraEveryGames
    }
}
