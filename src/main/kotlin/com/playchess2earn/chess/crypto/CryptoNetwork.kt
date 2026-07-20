package com.playchess2earn.chess.crypto


/**
 * A blockchain network we accept deposits on. A network — not a token — owns an
 * address: one ETH address receives both USDT and USDC, likewise on Tron.
 *
 * [bip44CoinType] is the `coin_type` in the BIP-44 path `m/44'/{coinType}'/0'/0/i`
 * (60 = Ethereum, 195 = Tron); it is a derivation parameter only, the column
 * stores the enum name.
 */
enum class CryptoNetwork(val bip44CoinType: Int) {
    ETH(60),
    TRX(195),
}
