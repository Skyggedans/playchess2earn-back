package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.CryptoDeposit
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.enums.CryptoDepositStatus
import com.playchess2earn.chess.enums.CryptoNetwork
import org.springframework.data.repository.CrudRepository

/**
 * Репозиторий крипто-депозитов [CryptoDeposit].
 *
 * Ключевые лукапы:
 *   - [findByNetworkAndTxHashAndLogIndex] — idempotency check в мониторах
 *     (если депозит уже записан — не обрабатываем повторно).
 *   - [findAllByStatus] — выборка для воркеров: подтверждение, зачисление, sweep.
 *   - [findAllByUserOrderByCreatedAtDesc] — история депозитов в UI.
 */
interface CryptoDepositRepository : CrudRepository<CryptoDeposit, Long> {
    fun findByNetworkAndTxHashAndLogIndex(
        network: CryptoNetwork,
        txHash: String,
        logIndex: Int,
    ): CryptoDeposit?

    fun findAllByStatus(status: CryptoDepositStatus): List<CryptoDeposit>
    fun findAllByNetworkAndStatus(network: CryptoNetwork, status: CryptoDepositStatus): List<CryptoDeposit>
    fun findAllByUserOrderByCreatedAtDesc(user: User): List<CryptoDeposit>
}
