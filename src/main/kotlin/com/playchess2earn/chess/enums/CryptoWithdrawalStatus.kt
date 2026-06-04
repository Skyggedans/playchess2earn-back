package com.playchess2earn.chess.enums

/**
 * Жизненный цикл запроса на вывод средств.
 *
 *   REQUESTED  → пользователь подал заявку, средства зарезервированы в `UserBalance.pendingAmount`
 *   APPROVED   → одобрено (автоматически по правилам или вручную админом)
 *   PROCESSING → подписана и отправлена транзакция в блокчейн
 *   COMPLETED  → транзакция подтверждена, баланс окончательно списан
 *
 *   REJECTED   → отказано (вернуть резерв в available)
 *   FAILED     → ошибка отправки/исполнения (вернуть резерв в available, разобраться)
 */
enum class CryptoWithdrawalStatus {
    REQUESTED,
    APPROVED,
    PROCESSING,
    COMPLETED,
    REJECTED,
    FAILED,
}
