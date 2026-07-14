package com.playchess2earn.chess.tribunal


/**
 * A Tribunal case category. Each carries the reputation [penaltyDelta] a GUILTY
 * verdict applies (aligned to the reputation rules table), the [verdictReason]
 * recorded on the reputation event, and a human [penaltySummary] for the archive.
 */
enum class TribunalCaseType(
    val title: String,
    val penaltyDelta: Int,
    val verdictReason: String,
    val penaltySummary: String,
) {
    CHAT_ABUSE(
        "Chat abuse",
        -5,
        "Chat abuse confirmed by Tribunal",
        "−5 reputation · 7-day chat mute",
    ),
    SANDBAGGING(
        "Sandbagging",
        -15,
        "Sandbagging confirmed by Tribunal",
        "−15 reputation · winnings from the flagged pool returned",
    ),
    WIN_TRADING(
        "Win-trading",
        -25,
        "Win-trading confirmed by Tribunal",
        "−25 reputation · both accounts penalized",
    ),
    MULTI_ACCOUNTING(
        "Multi-accounting",
        -30,
        "Multi-accounting confirmed by Tribunal",
        "−30 reputation · all linked accounts penalized",
    ),
    ENGINE_ASSISTANCE(
        "Engine assistance",
        -40,
        "Engine assistance confirmed by Tribunal",
        "−40 reputation · winnings from the flagged games returned",
    ),
}
