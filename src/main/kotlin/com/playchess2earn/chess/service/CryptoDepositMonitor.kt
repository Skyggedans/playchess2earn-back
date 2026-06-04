package com.playchess2earn.chess.service

import com.playchess2earn.chess.enums.CryptoNetwork

/**
 * Мониторинг депозитов в конкретной блокчейн-сети.
 *
 * Один тик делает:
 *   1. Сканирует новые блоки на наши адреса (из [com.playchess2earn.chess.entity.CryptoAddress]).
 *   2. Создаёт записи [com.playchess2earn.chess.entity.CryptoDeposit] в статусе DETECTED.
 *   3. Обновляет confirmations у уже существующих pending депозитов.
 *   4. Депозиты с достаточным числом подтверждений переходят в CONFIRMED →
 *      [CryptoBalanceService.creditDeposit] зачисляет USD на баланс.
 *
 * Реализации (по одной на сеть): `CryptoEthDepositMonitorImpl`, `CryptoTrxDepositMonitorImpl`.
 *
 * Вызывается из `CryptoDepositMonitorScheduler` по cron-интервалу из конфига.
 */
interface CryptoDepositMonitor {
    /** Сеть, которую обслуживает этот монитор. */
    val network: CryptoNetwork

    /**
     * Один цикл опроса. Должен быть устойчив к ошибкам (ловит исключения внутри),
     * чтобы scheduler мог продолжать вызывать.
     */
    fun tick()
}
