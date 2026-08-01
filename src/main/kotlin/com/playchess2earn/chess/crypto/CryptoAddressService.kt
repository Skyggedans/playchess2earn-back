package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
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
    fun getOrCreate(
        user: User,
        network: CryptoNetwork,
    ): CryptoAddress {
        val userId = user.id!!

        cryptoAddressRepository.findByUserIdAndNetwork(userId, network)?.let { return it }

        // A client asking for a network we haven't turned on is a bad request,
        // not a server fault: an unhandled exception here re-dispatches to
        // /error, which the catch-all `authenticated` rule answers with 401 —
        // and the frontend reads that as a dead session and signs the user out.
        if (!cryptoProperties.network(network).enabled) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Network $network is not enabled")
        }

        val generator = generatorsByNetwork.getValue(network)
        val address =
            CryptoAddress(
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

    fun getUserAddresses(user: User): List<CryptoAddress> = cryptoAddressRepository.findAllByUserId(user.id!!)

    fun findByAddress(
        network: CryptoNetwork,
        address: String,
    ): CryptoAddress? = cryptoAddressRepository.findByNetworkAndAddress(network, address)
}
