package com.playchess2earn.chess.crypto


/**
 * A stablecoin we accept. Prefixed `Crypto` to avoid colliding with the existing
 * refresh-`Token` entity. Both are USD-pegged 1:1 and both use 6 decimals on ETH
 * and Tron (not 18 — a wrong scale is catastrophic; decimals come from config).
 */
enum class CryptoToken {
    USDT,
    USDC,
}
