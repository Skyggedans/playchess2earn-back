package com.playchess2earn.chess.crypto.dto

/**
 * Which money this deployment's chains carry (EG-851): `TESTNET`, `MAINNET`,
 * or `OFF` while no crypto network is on. The client shows the test-money
 * ribbon on `TESTNET` and nothing otherwise, and reads anything else — an older
 * server's 404 included — as `OFF`.
 */
data class CryptoNetworkModeDto(
    val mode: String,
)
