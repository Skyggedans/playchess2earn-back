package com.playchess2earn.chess.crypto

/**
 * Which money a deployment's chains carry (EG-851): test coins on Sepolia and
 * Nile, or real ones on Ethereum and TRON mainnet.
 *
 * The test site and the real site run on separate databases, and this is the
 * mark that keeps them separate: [CryptoNetworkModeGuard] writes it into the
 * database on the first boot with a network on and refuses any later boot that
 * names the other one.
 */
enum class CryptoNetworkMode {
    TESTNET,
    MAINNET,
}
