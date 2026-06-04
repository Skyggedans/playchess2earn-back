package com.playchess2earn.chess.service

import com.playchess2earn.chess.entity.CryptoDeposit
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.entity.UserBalance

/**
 * Управление внутренним балансом пользователя ([UserBalance]) с точки зрения крипты.
 *
 * Отдельный сервис от [com.playchess2earn.chess.service.MoneyService] — тот про игровую
 * механику (резерв ставки, комиссии), а здесь — про увеличение/уменьшение баланса
 * при крипто-операциях.
 *
 * На Этапе 2 нужен только `creditDeposit`. `reserveForWithdrawal`/`debitForCompletedWithdrawal`
 * добавятся на Этапе 4 (запросы на вывод).
 *
 * Реализация: [com.playchess2earn.chess.service.impl.CryptoBalanceServiceImpl]
 */
interface CryptoBalanceService {

    /** Возвращает баланс или создаёт пустой, если ещё не существовал. */
    fun getOrCreate(user: User, currency: String = DEFAULT_CURRENCY): UserBalance

    /** Только чтение — `null` если у пользователя нет баланса в этой валюте. */
    fun find(user: User, currency: String = DEFAULT_CURRENCY): UserBalance?

    /**
     * Зачисляет USD-эквивалент подтверждённого депозита на баланс пользователя.
     *
     * **Идемпотентно**: если депозит уже в статусе CREDITED/SWEEPING/SWEPT — повторное
     * зачисление не происходит. Это защита от двойного крединга при ретраях.
     *
     * Депозит должен прийти в статусе CONFIRMED. После успешного кредита переводится
     * в CREDITED, в [com.playchess2earn.chess.entity.BalanceTransaction] записывается строка.
     */
    fun creditDeposit(deposit: CryptoDeposit): UserBalance

    companion object {
        const val DEFAULT_CURRENCY: String = "USD"
    }
}
