package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.CryptoAddress
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.enums.CryptoNetwork
import org.springframework.data.repository.CrudRepository

/**
 * Репозиторий депозитных адресов [CryptoAddress].
 *
 * Ключевые лукапы:
 *   - [findByUserAndNetwork] — выдача адреса пользователю в `WalletController`.
 *   - [findByNetworkAndAddress] — обратный поиск из мониторов депозитов
 *     (по входящему Transfer-событию находим, какому пользователю зачислить).
 *   - [findAllByNetwork] — выгрузка всех адресов сети для сторонних сервисов.
 */
interface CryptoAddressRepository : CrudRepository<CryptoAddress, Long> {
    fun findByUserAndNetwork(user: User, network: CryptoNetwork): CryptoAddress?
    fun findByNetworkAndAddress(network: CryptoNetwork, address: String): CryptoAddress?
    fun findByUser(user: User): List<CryptoAddress>
    fun findAllByNetwork(network: CryptoNetwork): List<CryptoAddress>
}
