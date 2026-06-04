package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.CryptoWithdrawal
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.enums.CryptoWithdrawalStatus
import org.springframework.data.repository.CrudRepository

/**
 * Репозиторий запросов на вывод [CryptoWithdrawal].
 *
 * Ключевые лукапы:
 *   - [findAllByStatus] — выборка `REQUESTED` для админ-панели, `APPROVED` для воркера отправки.
 *   - [findAllByUserOrderByCreatedAtDesc] — история выводов в UI пользователя.
 */
interface CryptoWithdrawalRepository : CrudRepository<CryptoWithdrawal, Long> {
    fun findAllByStatus(status: CryptoWithdrawalStatus): List<CryptoWithdrawal>
    fun findAllByUserOrderByCreatedAtDesc(user: User): List<CryptoWithdrawal>
    fun findAllByUserAndStatus(user: User, status: CryptoWithdrawalStatus): List<CryptoWithdrawal>
}
