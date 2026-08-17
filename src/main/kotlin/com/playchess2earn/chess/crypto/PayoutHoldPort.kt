package com.playchess2earn.chess.crypto

/**
 * Why a user's withdrawal must not auto-approve right now, or null if nothing
 * stands in its way.
 *
 * Declared here rather than in the module that answers it so the money code
 * never imports due-process types, and so later reasons — KYC, AML, a manual
 * finance hold — arrive as another implementation instead of another `if` in
 * the withdrawal path.
 *
 * A hold never rejects and never freezes a balance. It only withholds the
 * automatic approval, leaving the request in front of a human; the funds are
 * already reserved by the ordinary withdrawal flow either way.
 */
interface PayoutHoldPort {
    fun holdReason(userId: Long): String?
}
