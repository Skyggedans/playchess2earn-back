package com.playchess2earn.chess.referral

/**
 * The state of one reward in the history log. Reflects whether the reward has
 * been paid into the wallet ledger yet (the referral's `creditedAt`).
 *
 * There is no `WITHDRAW` arm here: the referral only ever credits — once the
 * money lands in the wallet balance, withdrawal is the wallet's concern.
 */
enum class ReferralAccrualState {
    /** Cleared the fair-play window; counted towards "available". */
    PAID,

    /** Still held while recent games settle; counted towards "clearing". */
    CLEARING,
}
