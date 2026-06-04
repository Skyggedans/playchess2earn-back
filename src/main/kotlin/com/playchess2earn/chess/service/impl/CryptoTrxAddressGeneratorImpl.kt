package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.enums.CryptoNetwork
import com.playchess2earn.chess.service.CryptoAddressGenerator
import com.playchess2earn.chess.service.CryptoMasterSeedService
import com.playchess2earn.chess.service.GeneratedAddress
import com.playchess2earn.chess.util.CryptoBase58
import org.springframework.stereotype.Service
import org.web3j.crypto.Keys
import org.web3j.utils.Numeric

/**
 * Генератор Tron-адресов (TRC-20-совместимых).
 *
 * Tron использует ту же эллиптическую кривую secp256k1, что и Ethereum — поэтому из
 * одного master seed можно деривировать ключи для обеих сетей независимо.
 *
 * Алгоритм формирования адреса:
 *   1. Деривируем ключ по пути m/44'/195'/0'/0/{index}.
 *   2. Считаем 20-байтный "raw address" так же, как в Ethereum (последние 20 байт keccak256).
 *   3. Префиксируем байтом 0x41 (mainnet) → 21 байт payload.
 *   4. Base58Check кодируем (SHA256-SHA256 чексум + Base58) → строка из 34 символов, начинающаяся с 'T'.
 *
 * Шаги 3-4 — отличие от Ethereum. Для (1) и (2) используем web3j (это всё ещё secp256k1 + keccak256).
 */
@Service
class CryptoTrxAddressGeneratorImpl(
    private val masterSeedService: CryptoMasterSeedService,
) : CryptoAddressGenerator {

    override val network: CryptoNetwork = CryptoNetwork.TRX

    override fun generate(index: Long): GeneratedAddress {
        val keyPair = masterSeedService.deriveKey(network, index)

        // Шаг 1-2: 20-байтный raw address (как в Ethereum)
        val rawAddressHex = Keys.getAddress(keyPair.publicKey)
        val rawAddressBytes = Numeric.hexStringToByteArray(rawAddressHex)

        // Шаг 3: добавляем префикс 0x41 → 21 байт payload
        val payload = ByteArray(21).apply {
            this[0] = TRON_MAINNET_PREFIX
            System.arraycopy(rawAddressBytes, 0, this, 1, 20)
        }

        // Шаг 4: Base58Check (внутри добавится 4-байтная двойная-SHA256 чексума)
        val address = CryptoBase58.encodeChecked(payload)

        return GeneratedAddress(
            address = address,
            derivationPath = "m/44'/${network.bip44CoinType}'/0'/0/$index",
        )
    }

    private companion object {
        /** Префиксный байт для адреса в основной сети Tron. Testnet был бы 0xa0. */
        const val TRON_MAINNET_PREFIX: Byte = 0x41
    }
}
