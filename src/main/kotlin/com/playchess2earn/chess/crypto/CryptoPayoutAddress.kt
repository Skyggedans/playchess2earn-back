package com.playchess2earn.chess.crypto

/**
 * A destination a user has already been paid out to. Auto-withdrawal may only
 * target one of these, so a stolen account gains no new place to send money.
 */
data class CryptoPayoutAddress(
    val network: CryptoNetwork,
    val token: CryptoToken,
    val address: String,
)
