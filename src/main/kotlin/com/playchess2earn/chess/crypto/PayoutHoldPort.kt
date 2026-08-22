package com.playchess2earn.chess.crypto

import java.time.Duration

/**
 * A reason a withdrawal must not auto-approve yet, and how long that lasts.
 *
 * [delay] null means "until a human looks" — the original and still the common
 * case, for a fair-play review that ends when the case does. A non-null [delay]
 * means the request may approve itself once that long has passed, which is what
 * lets the profile promise "withdrawals held 48 h" and have it be literally true
 * rather than "held until somebody notices".
 */
data class PayoutHold(
    val reason: String,
    val delay: Duration?,
)

/**
 * Why a user's withdrawal must not auto-approve right now, or null if nothing
 * stands in its way.
 *
 * Declared here rather than in the module that answers it so the money code
 * never imports due-process types, and so later reasons — KYC, AML, a manual
 * finance hold — arrive as another branch in one implementation instead of
 * another `if` in the withdrawal path.
 *
 * **One implementation only.** `CryptoWithdrawalService` injects a single
 * [PayoutHoldPort]; a second `@Component` implementing it fails context startup
 * with `NoUniqueBeanDefinitionException`, so a new reason is a branch inside the
 * existing adapter, not a new bean.
 *
 * A hold never rejects and never freezes a balance. It only withholds the
 * automatic approval, leaving the request in front of a human — or, with a
 * [PayoutHold.delay], in front of a clock; the funds are already reserved by the
 * ordinary withdrawal flow either way.
 */
interface PayoutHoldPort {
    fun hold(userId: Long): PayoutHold?
}
