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
     * mute or a clawback in their [penaltySummary], not a lock. Both now exist —
     * see [chatMuteDays] and [refundsVictim]. Pinned by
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
    /**
     * Whether a GUILTY verdict pays the player on the other side of the board
     * back their stake and the platform's fee on it.
     *
     * Beside [chatMuteDays] and for the same reason: it IS the published
     * sentence. ENGINE_ASSISTANCE's summary has promised "winnings from the
     * flagged games returned" since the type shipped, and until now nothing
     * carried it out.
     *
     * Only ENGINE_ASSISTANCE. Sandbagging is deliberate LOSING, so there is no
     * beaten opponent to repay; win-trading and multi-accounting are collusion
     * between accounts rather than a victim on the far side of one game.
     */
    val refundsVictim: Boolean = false,
    /**
     * Whether a GUILTY verdict takes the round its case names out of the series
     * score and the head-to-head record, when the accused won it (EG-445).
     *
     * Only ENGINE_ASSISTANCE — the fair-play case. A chat verdict says nothing
     * about the board, a sandbagger lost on purpose, and the collusion types
     * are decided about accounts rather than one round's result.
     */
    val annulsWonRound: Boolean = false,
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
        // Was "· winnings from the flagged pool returned". There is no pool in
        // the schema and no victim to repay — sandbagging is losing on purpose —
        // so the promise was retired rather than left standing unkept.
        "−15 reputation",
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
        refundsVictim = true,
        annulsWonRound = true,
    ),
}
