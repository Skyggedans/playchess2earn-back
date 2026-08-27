package com.playchess2earn.chess.crypto

/**
 * Who filed a withdrawal.
 *
 * This used to be inferred from `filedByAutoWithdrawal`, which was true for
 * both machine paths and so happened to mean "nobody is at the keyboard" —
 * correctly, but by accident of naming. Anything that must ask that question
 * deserves to ask it out loud: a confirmation code cannot be typed by a
 * scheduler, and a self-exclusion payout is a promise to return money rather
 * than a request to send some.
 *
 * The stored `filedByAutoWithdrawal` flag keeps its old meaning — it exists so
 * a later rejection knows whether to pause a standing instruction — and is
 * derived from this at the write.
 */
enum class CryptoWithdrawalOrigin {
    /** A person filled in the withdrawal form. */
    USER,

    /** The standing auto-withdrawal instruction reached its threshold. */
    AUTO_INSTRUCTION,

    /** A self-exclusion is returning the balance to its owner. */
    SELF_EXCLUSION,
    ;

    /** Whether a person is present to answer for this request. */
    val isHuman: Boolean get() = this == USER
}
