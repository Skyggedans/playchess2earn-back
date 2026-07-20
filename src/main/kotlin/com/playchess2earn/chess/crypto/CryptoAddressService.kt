package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.user.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional


/**
 * The address API for the rest of the code. [getOrCreate] is idempotent: the
 * first call derives and persists, later calls return the same row.
 *
 * The derivation index is the user's id — deterministic and unique, so two
 * concurrent first-time calls derive the identical address; the DB unique
 * constraint catches the duplicate insert and the loser re-reads the winner's
 * row. [findByAddress] is the reverse lookup deposit monitors use.
 */
@Service
class CryptoAddressService(
    private val cryptoAddressRepository: CryptoAddressRepository,
    private val cryptoMasterSeedService: CryptoMasterSeedService,
    private val cryptoProperties: CryptoProperties,
    generators: List<CryptoAddressGenerator>,
) {
    private val generatorsByNetwork = generators.associateBy { it.network }

    @Transactional
    fun getOrCreate(user: User, network: CryptoNetwork): CryptoAddress {
        val userId = user.id!!

        cryptoAddressRepository.findByUserIdAndNetwork(userId, network)?.let { return it }

        require(cryptoProperties.network(network).enabled) { "Network $network is not enabled" }

        val generator = generatorsByNetwork.getValue(network)
        val address = CryptoAddress(
            user = user,
            network = network,
            address = generator.generate(userId),
            derivationIndex = userId,
            derivationPath = cryptoMasterSeedService.derivationPath(network, userId),
        )

        return try {
            cryptoAddressRepository.saveAndFlush(address)
        } catch (_: DataIntegrityViolationException) {
            cryptoAddressRepository.findByUserIdAndNetwork(userId, network)!!
        }
    }

    fun getUserAddresses(user: User): List<CryptoAddress> =
        cryptoAddressRepository.findAllByUserId(user.id!!)

    fun findByAddress(network: CryptoNetwork, address: String): CryptoAddress? =
        cryptoAddressRepository.findByNetworkAndAddress(network, address)
}
