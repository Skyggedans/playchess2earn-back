package com.playchess2earn.chess.referral

import com.playchess2earn.chess.game.ReferralPort
import org.springframework.stereotype.Component


/**
 * Accrues referral rewards from game outcomes, implementing the `game` module's
 * [ReferralPort] so `game` need not depend on `referral`.
 */
@Component
class ReferralAdapter(
    private val referralService: ReferralService,
) : ReferralPort {
    override fun recordPaidGameFinished(userId: Long) {
        referralService.recordPaidGameFinished(userId)
    }
}
