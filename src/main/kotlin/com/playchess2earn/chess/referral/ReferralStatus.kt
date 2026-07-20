package com.playchess2earn.chess.referral


/**
 * How far an attributed invitee has come. There is deliberately no `INVITED`
 * arm: a link visit is anonymous, so an invite that never became an account has
 * no one to name. The funnel's "invited" stage is counted from
 * [ReferralVisit]s instead — see [ReferralQueryService.getSummary].
 */
enum class ReferralStatus {
    /** Signed up with the code, but has not finished a paid game yet. */
    JOINED,

    /** Finished their first paid game — the referrer's reward has accrued. */
    ACTIVE,
}
