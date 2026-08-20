package com.playchess2earn.chess.user

/**
 * What a [Token] row is for.
 *
 * Without this the two flows shared one undifferentiated table, so a
 * password-reset link redeemed at `/user/confirm` verified an e-mail, and a
 * confirmation link could be spent setting a password. The discriminator is what
 * makes each token mean exactly one thing.
 */
enum class TokenType(
    /** How long a freshly minted token of this kind stays redeemable. */
    val lifetimeMillis: Long,
) {
    /** E-mail verification. 24h -- the span the "link expired" screen promises. */
    EMAIL_CONFIRM(24 * 60 * 60 * 1000L),

    /** Password reset. 1h -- deliberately short; it can change a credential. */
    PASSWORD_RESET(60 * 60 * 1000L),
}
