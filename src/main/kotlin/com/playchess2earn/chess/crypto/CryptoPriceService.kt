package com.playchess2earn.chess.crypto

import org.springframework.stereotype.Service
import java.math.BigDecimal


/**
 * Converts a token amount to USD. USDT and USDC are pegged 1:1, so the value is
 * the amount itself; the rate is frozen into the deposit at detection.
 *
 * TODO: when a volatile asset (ETH/TRX/BTC) becomes a payment token, replace
 * with a CoinGecko-backed rate (cached ~60s).
 */
@Service
class CryptoPriceService {
    fun toUsd(token: CryptoToken, amount: BigDecimal): BigDecimal = amount
}
