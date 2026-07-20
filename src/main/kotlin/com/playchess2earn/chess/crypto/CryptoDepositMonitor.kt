package com.playchess2earn.chess.crypto


/**
 * Scans one network for inbound deposits. Spring collects the implementations so
 * the scheduler can drive each on its own interval. [tick] is one scan cycle:
 * detect new transfers → advance confirmations → credit the confirmed. It must
 * catch its own errors so one bad cycle (or one network) never stops the others.
 */
interface CryptoDepositMonitor {
    val network: CryptoNetwork

    fun tick()
}
