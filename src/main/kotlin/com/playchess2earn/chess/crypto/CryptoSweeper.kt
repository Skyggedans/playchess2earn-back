package com.playchess2earn.chess.crypto


/**
 * Sweeps a credited deposit off the user's address onto the hot wallet, so funds
 * aren't left spread across thousands of addresses. Per network because the
 * mechanics differ (ETH gas-station, Tron energy). Spring collects the impls for
 * [com.playchess2earn.chess.crypto.schedulers] to drive.
 *
 * NOTE: the on-chain signing/broadcasting here is only fully verifiable on a
 * testnet run (Sepolia / Nile) — the pure decision logic is unit-tested, but a
 * signed-off testnet sweep must gate any prod enablement.
 */
interface CryptoSweeper {
    val network: CryptoNetwork

    /** Advances an in-progress sweep: fund gas, or broadcast the token transfer. */
    fun sweep(deposit: CryptoDeposit)

    /** Checks a broadcast sweep for confirmation and finalises SWEPT / FAILED. */
    fun pollSweep(deposit: CryptoDeposit)
}
