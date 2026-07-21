package com.playchess2earn.chess.referral

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Pays cleared referral rewards into the wallet ledger — the referrer's reward
 * and the invitee's welcome bonus — once a referral's clearing window has passed.
 *
 * [creditReferral] re-loads the row inside its own transaction (the ids come from
 * a detached list) and is idempotent via the `credited_at` stamp, so a re-run,
 * or two scheduler ticks racing, never double-pays.
 */
@Service
class ReferralPayoutService(
    private val referralRepository: ReferralRepository,
    private val moneyService: MoneyService,
) {
    fun pendingPayoutIds(): List<Long> =
        referralRepository
            .findAllByStatusAndCreditedAtIsNullAndAvailableAtLessThanEqual(ReferralStatus.ACTIVE, Date.from(Instant.now()))
            .mapNotNull { it.id }

    @Transactional
    fun creditReferral(referralId: Long) {
        val referral = referralRepository.findById(referralId).orElse(null) ?: return

        if (referral.status != ReferralStatus.ACTIVE || referral.creditedAt != null) return

        val reference = referralId.toString()

        credit(referral.referrer, referral.rewardAmount, reference)
        credit(referral.invitee, referral.friendBonusAmount, reference)

        referralRepository.save(referral.copy(creditedAt = Date.from(Instant.now())))
    }

    private fun credit(
        user: User,
        amount: BigDecimal?,
        reference: String,
    ) {
        if (amount == null || amount <= BigDecimal.ZERO) return

        moneyService.credit(user, amount, BalanceTxType.REFERRAL_BONUS, REFERENCE_TYPE, reference)
    }

    private companion object {
        const val REFERENCE_TYPE = "Referral"
    }
}
