package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.enums.CryptoToken
import com.playchess2earn.chess.service.CryptoPriceService
import org.springframework.stereotype.Service
import java.math.BigDecimal

/**
 * Простая реализация: USDT и USDC = 1 USD.
 *
 * Реальный USDT может торговаться в диапазоне $0.998–$1.002, но для нашего use case
 * (gaming-балансы $5–$500) это в пределах шума и не оправдывает интеграцию с oracle.
 *
 * TODO: при добавлении волатильных монет нужен CoinGecko/Chainlink + кеш с TTL=60s.
 */
@Service
class CryptoPriceServiceImpl : CryptoPriceService {
    override fun toUsd(amount: BigDecimal, token: CryptoToken): BigDecimal = when (token) {
        CryptoToken.USDT, CryptoToken.USDC -> amount  // peg 1:1
    }
}
