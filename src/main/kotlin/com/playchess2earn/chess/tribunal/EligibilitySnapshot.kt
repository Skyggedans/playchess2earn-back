package com.playchess2earn.chess.tribunal

import java.math.BigDecimal


/** A user's have/need standing against the moderator requirements — drives the
 *  "Become a moderator" checklist. */
data class EligibilitySnapshot(
    val reputationHave: Int,
    val reputationNeed: Int,
    val gamesHave: Int,
    val gamesNeed: Int,
    val accountAgeMonthsHave: Int,
    val accountAgeMonthsNeed: Int,
    val calibrationPassed: Boolean = false,
    /** Best score so far, or null if never sat. */
    val calibrationScore: Int? = null,
    val calibrationPassMark: Int = 0,
    val calibrationQuestions: Int = 0,
    val bondHeldUsd: BigDecimal = BigDecimal.ZERO,
    val bondRequiredUsd: BigDecimal = BigDecimal.ZERO,
) {
    /**
     * The three axes a candidate cannot act on today: they are earned over
     * months, not chosen.
     *
     * Load-bearing, and not merely informational. The client enables its call
     * to action on [meetsAll], which now also demands a calibration pass and a
     * posted bond — neither of which can be started without the button. Without
     * this, the button can never be pressed and the whole path deadlocks.
     */
    val meetsBaseline: Boolean
        get() = reputationHave >= reputationNeed &&
            gamesHave >= gamesNeed &&
            accountAgeMonthsHave >= accountAgeMonthsNeed

    val meetsAll: Boolean
        get() = meetsBaseline && calibrationPassed && bondHeldUsd >= bondRequiredUsd
}
