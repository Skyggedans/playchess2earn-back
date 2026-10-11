package com.playchess2earn.chess.crypto

import org.redisson.api.RedissonClient
import org.springframework.stereotype.Component
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import java.math.BigInteger
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Hands out Ethereum nonces for the hot wallet. The hot wallet is the "from"
 * address for BOTH sweep gas top-ups and withdrawals, so a single shared,
 * synchronised counter per address is required — two independent nonce sources on
 * one address would collide and stick transactions.
 *
 * Seeded lazily from `eth_getTransactionCount(pending)`. A send that throws
 * forces a re-seed so the next attempt re-reads the chain.
 */
@Component
class CryptoNonceManager(
    private val ethWeb3j: Web3j,
    private val redissonClient: RedissonClient,
    private val cryptoProperties: CryptoProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val counters = ConcurrentHashMap<String, AtomicLong>()

    /**
     * Runs [send] with the wallet's next nonce. A return means the transaction
     * may be on its way, so the nonce is spent; a throw means it is not, and
     * the next send re-reads the chain.
     */
    @Synchronized
    fun <T> withNextNonce(
        address: String,
        send: (BigInteger) -> T,
    ): T {
        val wallet = address.lowercase()
        val counter =
            counters.getOrPut(wallet) {
                val pending =
                    ethWeb3j
                        .ethGetTransactionCount(address, DefaultBlockParameterName.PENDING)
                        .send()
                        .transactionCount

                AtomicLong(pending.toLong())
            }

        val result =
            try {
                send(BigInteger.valueOf(counter.get()))
            } catch (e: Exception) {
                counters.remove(wallet)

                throw e
            }

        counter.incrementAndGet()

        return result
    }
}
