package com.playchess2earn.chess.game


/**
 * Records the referral consequences of game outcomes. The implementing adapter
 * lives in the `referral` module (which already depends on `game` and `user`),
 * so `game` stays free of a dependency on `referral` — the edge points the right
 * way and no Spring Modulith cycle forms.
 */
interface ReferralPort {
    /**
     * A player finished a paid game. Their first one turns their referral
     * ACTIVE and accrues the referrer's reward; later ones are no-ops.
     */
    fun recordPaidGameFinished(userId: Long)
}
