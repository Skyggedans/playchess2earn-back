package com.playchess2earn.chess.crypto

/**
 * What a second, independent chain source says about a deposit the deposit
 * monitor's own node reported (EG-860).
 */
enum class CryptoDepositVerdict {
    /** The same transfer, as deep as required: credit it. */
    MATCHES,

    /**
     * The source holds the transaction and it says something else: reverted,
     * another token, recipient, amount, log or block. Never credited on the
     * first node's word.
     */
    MISMATCH,

    /** Not seen yet, not deep enough yet, or the source did not answer: ask again next tick. */
    UNAVAILABLE,
}

/**
 * A second source for one network. Present only while that network has a
 * second source configured; a network without one credits on its monitor's
 * node alone, which the boot guard allows off MAINNET only.
 */
interface CryptoDepositVerifier {
    val network: CryptoNetwork

    fun verify(deposit: CryptoDeposit): CryptoDepositVerdict
}
