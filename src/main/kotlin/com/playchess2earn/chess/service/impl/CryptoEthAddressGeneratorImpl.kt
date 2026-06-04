package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.enums.CryptoNetwork
import com.playchess2earn.chess.service.CryptoAddressGenerator
import com.playchess2earn.chess.service.CryptoMasterSeedService
import com.playchess2earn.chess.service.GeneratedAddress
import org.springframework.stereotype.Service
import org.web3j.crypto.Keys

/**
 * Генератор Ethereum-адресов (EVM).
 *
 * Алгоритм (из жёлтой книги Ethereum):
 *   1. Деривируем secp256k1 ключ по пути m/44'/60'/0'/0/{index}.
 *   2. Из 64-байтного несжатого публичного ключа (X || Y) считаем keccak256.
 *   3. Берём последние 20 байт хеша → "сырой" адрес.
 *   4. Применяем EIP-55 чексумный регистр символов — итоговая строка "0x{hex}".
 *
 * web3j делает шаги 2-4 в одном вызове [Keys.toChecksumAddress] поверх [Keys.getAddress].
 *
 * Этот же адрес используется для всех EVM-сетей (BSC, Polygon, Arbitrum и т.д.),
 * если мы их когда-то добавим — менять ничего не нужно, просто новый [CryptoNetwork].
 */
@Service
class CryptoEthAddressGeneratorImpl(
    private val masterSeedService: CryptoMasterSeedService,
) : CryptoAddressGenerator {

    override val network: CryptoNetwork = CryptoNetwork.ETH

    override fun generate(index: Long): GeneratedAddress {
        val keyPair = masterSeedService.deriveKey(network, index)
        val rawAddressHex = Keys.getAddress(keyPair.publicKey)         // 40 hex символов, без 0x
        val checksumAddress = Keys.toChecksumAddress("0x$rawAddressHex") // EIP-55 регистр
        return GeneratedAddress(
            address = checksumAddress,
            derivationPath = "m/44'/${network.bip44CoinType}'/0'/0/$index",
        )
    }
}
