package com.playchess2earn.chess.service

import com.playchess2earn.chess.enums.CryptoToken
import java.math.BigDecimal

/**
 * Конвертер количества токена в его USD-эквивалент.
 *
 * На старте поддерживаются только стейблкоины (USDT, USDC), привязанные к доллару 1:1.
 * Поэтому реализация — тривиальная, без обращения к oracle/cex.
 *
 * Если когда-то добавим волатильные монеты — нужно тянуть курс с CoinGecko/Chainlink
 * и кешировать. Конверсия должна фиксироваться в момент зачисления депозита
 * (CryptoDeposit.amountUsd) и больше не пересчитываться.
 *
 * Реализация: [com.playchess2earn.chess.service.impl.CryptoPriceServiceImpl]
 */
interface CryptoPriceService {
    /** Возвращает USD-эквивалент `amount` указанного токена. */
    fun toUsd(amount: BigDecimal, token: CryptoToken): BigDecimal
}
