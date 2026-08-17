package com.playchess2earn.chess.tribunal


/**
 * A Tribunal case category. Each carries the reputation [penaltyDelta] a GUILTY
 * verdict applies (aligned to the reputation rules table), the [verdictReason]
 * recorded on the reputation event, a human [penaltySummary] for the archive,
 * and the [lockPolicy] a GUILTY verdict applies to account access.
 */
enum class TribunalCaseType(
    val title: String,
    val penaltyDelta: Int,
    val verdictReason: String,
    val penaltySummary: String,
    /**
     * What a GUILTY verdict does to account access. The NONE types promise a
     * mute or a clawback in their [penaltySummary], not a lock. The mute now
     * exists — see [chatMuteDays] — the clawback still does not. Pinned by
     * `TribunalCaseTypeTest`: a sentencing change should require editing a test
     * that says so.
     */
    val lockPolicy: TribunalLockPolicy,
    /**
     * Days of chat mute a GUILTY verdict imposes, or null for none.
     *
     * Lives beside [penaltySummary] rather than in `TribunalProperties` because
     * it *is* the published sentence: the summary says "7-day chat mute" and
     * this is the seven. A configurable term would let the two drift, so the
     * platform would promise one thing and serve another.
     */
    val chatMuteDays: Long? = null,
) {
    CHAT_ABUSE(
        "Chat abuse",
        -5,
        "Chat abuse confirmed by Tribunal",
        "−5 reputation · 7-day chat mute",
        TribunalLockPolicy.NONE,
        chatMuteDays = 7,
    ),
    SANDBAGGING(
        "Sandbagging",
        -15,
        "Sandbagging confirmed by Tribunal",
        "−15 reputation · winnings from the flagged pool returned",
        TribunalLockPolicy.NONE,
    ),
    WIN_TRADING(
        "Win-trading",
        -25,
        "Win-trading confirmed by Tribunal",
        "−25 reputation · both accounts penalized",
        TribunalLockPolicy.NONE,
    ),
    MULTI_ACCOUNTING(
        "Multi-accounting",
        -30,
        "Multi-accounting confirmed by Tribunal",
        "−30 reputation · all linked accounts penalized",
        TribunalLockPolicy.TEMPORARY,
    ),
    ENGINE_ASSISTANCE(
        "Engine assistance",
        -40,
        "Engine assistance confirmed by Tribunal",
        "−40 reputation · winnings from the flagged games returned",
        TribunalLockPolicy.PERMANENT,
    ),
}
