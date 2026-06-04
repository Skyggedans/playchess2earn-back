package com.playchess2earn.chess.enums

/**
 * Поддерживаемые стейблкоины.
 *
 * Один токен может существовать в разных сетях (USDT-ERC20, USDT-TRC20).
 * Конкретный экземпляр токена в депозите/выводе определяется парой ([CryptoNetwork], [CryptoToken]).
 */
enum class CryptoToken {
    USDT,
    USDC,
}
