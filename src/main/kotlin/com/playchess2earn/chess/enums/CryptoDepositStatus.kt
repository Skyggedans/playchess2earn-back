package com.playchess2earn.chess.enums

/**
 * Жизненный цикл крипто-депозита.
 *
 * Нормальная цепочка переходов:
 *   DETECTED  → монитор увидел Transfer-событие в блокчейне
 *   CONFIRMED → достигнуто N подтверждений (12 для ETH, 20 для TRX)
 *   CREDITED  → USD-эквивалент зачислен на UserBalance
 *   SWEEPING  → начат перевод средств с адреса пользователя на hot wallet
 *   SWEPT     → перевод подтверждён, депозит закрыт
 *
 *   FAILED    → терминальное состояние при ошибке (например, реорг блокчейна).
 */
enum class CryptoDepositStatus {
    DETECTED,
    CONFIRMED,
    CREDITED,
    SWEEPING,
    SWEPT,
    FAILED,
}
