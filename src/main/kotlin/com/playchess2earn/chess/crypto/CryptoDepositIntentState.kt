package com.playchess2earn.chess.crypto


/**
 * What a deposit intent looks like to the person who created it.
 *
 * **Never persisted.** It is computed on every read from the attached deposits
 * and the clock, and there is deliberately no column for it: its inputs move on
 * their own — confirmations tick with the chain, a deposit turns CREDITED inside
 * the balance service, and the window lapses with no event at all. A stored copy
 * would have to be rewritten from three places across two monitors plus a
 * scheduler, and any missed write leaves a stale number on a money screen.
 *
 * Two ordering rules hold when computing it:
 *
 * - **Money outranks the clock.** If anything arrived, the state describes what
 *   arrived, even past the window. [EXPIRED] means only that the window closed
 *   and nothing came — never that a payment in flight was refused, since every
 *   transfer is credited regardless.
 * - **[REJECTED] sits below the money states.** A reorged transfer alongside a
 *   good one must not hide the good one; the failure is reported separately.
 */
enum class CryptoDepositIntentState {
    /** Nothing has arrived and the window is still open. */
    AWAITING,

    /** Something arrived but is still gathering confirmations. */
    DETECTED,

    /** Less than was promised has been credited. */
    PARTIAL,

    /** What was promised, give or take the configured tolerance. */
    MATCHED,

    /** More than was promised. Credited in full — an overpayment is not punished. */
    OVERPAID,

    /** The window closed with nothing on the address. */
    EXPIRED,

    /** The user started over. */
    CANCELLED,

    /** A newer intent for the same network and token replaced this one. */
    SUPERSEDED,

    /** Every transfer against this intent failed, and none survived. */
    REJECTED,
}
