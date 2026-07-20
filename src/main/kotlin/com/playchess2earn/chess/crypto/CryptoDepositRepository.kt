package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository


interface CryptoDepositRepository : JpaRepository<CryptoDeposit, Long> {
    fun findByNetworkAndTxHashAndLogIndex(
        network: CryptoNetwork,
        txHash: String,
        logIndex: Int,
    ): CryptoDeposit?

    fun findAllByStatus(status: CryptoDepositStatus): List<CryptoDeposit>

    fun findAllByNetworkAndStatusIn(
        network: CryptoNetwork,
        statuses: Collection<CryptoDepositStatus>,
    ): List<CryptoDeposit>

    fun countByStatusIn(statuses: Collection<CryptoDepositStatus>): Long
}
