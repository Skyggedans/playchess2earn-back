package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository


interface CryptoAddressRepository : JpaRepository<CryptoAddress, Long> {
    fun findByUserIdAndNetwork(userId: Long, network: CryptoNetwork): CryptoAddress?

    fun findByNetworkAndAddress(network: CryptoNetwork, address: String): CryptoAddress?

    fun findAllByUserId(userId: Long): List<CryptoAddress>

    fun findAllByNetwork(network: CryptoNetwork): List<CryptoAddress>
}
