package com.playchess2earn.chess.enums

/**
 * Тип движения в общем журнале баланса [BalanceTransaction].
 *
 * Покрывает источники пополнения, типы списаний и игровые операции — единый журнал
 * для крипто- и (будущих) фиатных операций, плюс игровая механика.
 *
 * Знак суммы определяется типом операции (зачисление = +, списание = −).
 */
enum class BalanceTxType {
    CRYPTO_DEPOSIT,
    CRYPTO_WITHDRAWAL,
    FIAT_DEPOSIT,
    FIAT_WITHDRAWAL,
    GAME_RESERVE,
    GAME_RESERVE_RELEASE,
    GAME_WIN,
    GAME_LOSS,
    COMMISSION,
    ADJUSTMENT,
}
