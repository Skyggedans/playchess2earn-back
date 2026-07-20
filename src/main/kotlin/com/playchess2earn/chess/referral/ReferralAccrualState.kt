package com.playchess2earn.chess.referral


/**
 * The state of one reward in the history log. Derived at read time from the
 * referral's `availableAt` — not stored.
 *
 * There is no `WITHDRAW` arm: withdrawal needs a wallet, and there isn't one
 * (see `money/MoneyService`), so credit only ever moves in one direction.
 */
enum class ReferralAccrualState {
    /** Cleared the fair-play window; counted towards "available". */
    PAID,

    /** Still held while recent games settle; counted towards "clearing". */
    CLEARING,
}
