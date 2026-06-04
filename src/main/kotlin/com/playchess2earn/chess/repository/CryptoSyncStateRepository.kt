package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.CryptoSyncState
import com.playchess2earn.chess.enums.CryptoNetwork
import org.springframework.data.repository.CrudRepository

/**
 * Репозиторий точки восстановления [CryptoSyncState].
 *
 * Используется мониторами: на старте цикла — `findByNetwork`, в конце — `save`.
 */
interface CryptoSyncStateRepository : CrudRepository<CryptoSyncState, Long> {
    fun findByNetwork(network: CryptoNetwork): CryptoSyncState?
}
