package com.playchess2earn.chess.tribunal


/** A user's have/need standing against the moderator requirements — drives the
 *  "Become a moderator" checklist. */
data class EligibilitySnapshot(
    val reputationHave: Int,
    val reputationNeed: Int,
    val gamesHave: Int,
    val gamesNeed: Int,
    val accountAgeMonthsHave: Int,
    val accountAgeMonthsNeed: Int,
) {
    val meetsAll: Boolean
        get() = reputationHave >= reputationNeed &&
            gamesHave >= gamesNeed &&
            accountAgeMonthsHave >= accountAgeMonthsNeed
}
