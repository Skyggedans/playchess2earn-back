package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository


interface CryptoSyncStateRepository : JpaRepository<CryptoSyncState, Long> {
    fun findByNetwork(network: CryptoNetwork): CryptoSyncState?
}
