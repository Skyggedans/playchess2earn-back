package com.playchess2earn.chess.crypto

import org.springframework.stereotype.Component
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong


/**
 * Hands out Ethereum nonces for the hot wallet. The hot wallet is the "from"
 * address for BOTH sweep gas top-ups and withdrawals, so a single shared,
 * synchronised counter per address is required — two independent nonce sources on
 * one address would collide and stick transactions.
 *
 * Seeded lazily from `eth_getTransactionCount(pending)`. [reset] forces a re-seed
 * after a broadcast failure so the next attempt re-reads the chain.
 */
@Component
class CryptoNonceManager(
    private val ethWeb3j: Web3j,
) {
    private val counters = ConcurrentHashMap<String, AtomicLong>()

    @Synchronized
    fun nextEthNonce(address: String): BigInteger {
        val counter = counters.getOrPut(address.lowercase()) {
            val pending = ethWeb3j
                .ethGetTransactionCount(address, DefaultBlockParameterName.PENDING)
                .send()
                .transactionCount

            AtomicLong(pending.toLong())
        }

        return BigInteger.valueOf(counter.getAndIncrement())
    }

    fun reset(address: String) {
        counters.remove(address.lowercase())
    }
}
