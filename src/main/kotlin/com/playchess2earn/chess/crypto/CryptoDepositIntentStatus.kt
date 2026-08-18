package com.playchess2earn.chess.crypto


/**
 * Whether a deposit intent still accepts arrivals.
 *
 * This answers exactly one question — may a newly-detected transfer attach to
 * this intent — and nothing else. What the user sees is a separate, derived
 * thing ([CryptoDepositIntentState]); in particular expiry is not a value here,
 * because it is a comparison against the clock and needs no writer.
 *
 * [CANCELLED] and [SUPERSEDED] are recorded rather than derived because "why is
 * this no longer open" cannot be read off a timestamp, and the wizard has to
 * tell "you started over" apart from "it timed out".
 *
 * Adding a value needs a Flyway migration widening the
 * `crypto_deposit_intents.status` CHECK (V21/V29 pattern) — ddl-auto will not.
 */
enum class CryptoDepositIntentStatus {
    OPEN,
    CANCELLED,
    SUPERSEDED,
}
