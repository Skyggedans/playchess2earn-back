package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.util.CryptoBase58
import org.springframework.stereotype.Component
import org.web3j.crypto.Keys
import org.web3j.utils.Numeric


/**
 * Turns a derivation index into a receive address for one network. Spring
 * collects the implementations into a `List<CryptoAddressGenerator>`, which
 * [CryptoAddressService] maps by [network] for O(1) lookup — a new network is a
 * new implementation and nothing else.
 */
interface CryptoAddressGenerator {
    val network: CryptoNetwork

    fun generate(index: Long): String
}

/**
 * Ethereum (and any EVM chain): keccak256 of the public key, last 20 bytes,
 * EIP-55 checksummed. The same address is valid on every EVM network.
 */
@Component
class CryptoEthAddressGenerator(
    private val cryptoMasterSeedService: CryptoMasterSeedService,
) : CryptoAddressGenerator {
    override val network = CryptoNetwork.ETH

    override fun generate(index: Long): String {
        val keyPair = cryptoMasterSeedService.deriveKey(network, index)
        val address = Keys.getAddress(keyPair.publicKey)

        return Keys.toChecksumAddress("0x$address")
    }
}

/**
 * Tron: the same 20-byte keccak address as Ethereum, prefixed with the mainnet
 * byte 0x41 and Base58Check-encoded into a 34-char address starting with 'T'.
 */
@Component
class CryptoTrxAddressGenerator(
    private val cryptoMasterSeedService: CryptoMasterSeedService,
) : CryptoAddressGenerator {
    override val network = CryptoNetwork.TRX

    override fun generate(index: Long): String {
        val keyPair = cryptoMasterSeedService.deriveKey(network, index)
        val raw20 = Numeric.hexStringToByteArray(Keys.getAddress(keyPair.publicKey))
        val payload = byteArrayOf(TRON_MAINNET_PREFIX) + raw20

        return CryptoBase58.encodeChecked(payload)
    }

    companion object {
        private const val TRON_MAINNET_PREFIX: Byte = 0x41
    }
}
