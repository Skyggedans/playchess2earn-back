package com.playchess2earn.chess.enums

/**
 * Поддерживаемые блокчейн-сети.
 *
 * Поле [bip44CoinType] — стандартизированный номер сети для BIP44-пути деривации:
 *   - ETH = 60  → m/44'/60'/0'/0/n  (Ethereum и все EVM-совместимые)
 *   - TRX = 195 → m/44'/195'/0'/0/n (Tron)
 *
 * Полный реестр coin types: SLIP-0044.
 */
enum class CryptoNetwork(val bip44CoinType: Int) {
    ETH(60),
    TRX(195),
}
