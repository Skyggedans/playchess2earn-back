package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.entity.CryptoAddress
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.enums.CryptoNetwork
import com.playchess2earn.chess.props.CryptoProperties
import com.playchess2earn.chess.repository.CryptoAddressRepository
import com.playchess2earn.chess.service.CryptoAddressGenerator
import com.playchess2earn.chess.service.CryptoAddressService
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Реализация фасада адресов.
 *
 * Ключевые правила:
 *   - **Индекс деривации = User.id** (детерминированно, уникально, ≤ 2^31-1).
 *   - **Адрес деривируется лениво** при первом запросе пользователя на данную сеть.
 *   - **Сеть должна быть включена** в [CryptoProperties.networks] — иначе rejected.
 *   - **Race-condition safe**: при одновременных запросах двух потоков опираемся на
 *     уникальный индекс БД (user_id, network); проигравший фетчит существующую запись.
 */
@Service
class CryptoAddressServiceImpl(
    private val cryptoAddressRepository: CryptoAddressRepository,
    private val cryptoProperties: CryptoProperties,
    generators: List<CryptoAddressGenerator>,
) : CryptoAddressService {

    private val log = LoggerFactory.getLogger(javaClass)

    /** Карта `network → generator`, заполняется Spring-ом через автосбор @Component-ов. */
    private val generatorsByNetwork: Map<CryptoNetwork, CryptoAddressGenerator> =
        generators.associateBy { it.network }

    @Transactional
    override fun getOrCreate(user: User, network: CryptoNetwork): CryptoAddress {
        require(isNetworkEnabled(network)) {
            "Network $network is disabled in configuration"
        }

        // Быстрый путь: адрес уже есть
        cryptoAddressRepository.findByUserAndNetwork(user, network)?.let { return it }

        val generator = generatorsByNetwork[network]
            ?: error("No address generator registered for network $network")
        val userId = requireNotNull(user.id) {
            "Cannot generate crypto address for unsaved User (id is null)"
        }

        val generated = generator.generate(userId)
        val entity = CryptoAddress(
            user = user,
            network = network,
            address = generated.address,
            derivationIndex = userId,
            derivationPath = generated.derivationPath,
        )

        return try {
            val saved = cryptoAddressRepository.save(entity)
            log.info(
                "Generated crypto address for user_id={} network={} path={}",
                userId, network, generated.derivationPath,
            )
            saved
        } catch (e: DataIntegrityViolationException) {
            // Гонка: параллельный поток уже создал такой же адрес → подтянем его и вернём.
            cryptoAddressRepository.findByUserAndNetwork(user, network)
                ?: throw e
        }
    }

    @Transactional(readOnly = true)
    override fun getUserAddresses(user: User): List<CryptoAddress> =
        cryptoAddressRepository.findByUser(user)

    @Transactional(readOnly = true)
    override fun findByAddress(network: CryptoNetwork, address: String): CryptoAddress? =
        cryptoAddressRepository.findByNetworkAndAddress(network, address)

    private fun isNetworkEnabled(network: CryptoNetwork): Boolean = when (network) {
        CryptoNetwork.ETH -> cryptoProperties.networks.eth.enabled
        CryptoNetwork.TRX -> cryptoProperties.networks.trx.enabled
    }
}
