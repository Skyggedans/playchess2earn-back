package com.playchess2earn.chess.crypto

import org.redisson.api.RMap
import org.redisson.api.RedissonClient
import org.redisson.client.codec.StringCodec
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import java.math.BigInteger
import java.time.Clock
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Hands out the hot wallet's nonces: one sequence for the whole cluster
 * (EG-514).
 *
 * The hot wallet is the sender of both the sweep's gas top-ups and every
 * withdrawal, and the two jobs run under different ShedLock names, so on two
 * replicas they run at once. A counter per JVM gave both replicas the same
 * nonce: one transaction was mined, the other refused or replaced, and a
 * withdrawal whose hash never got a receipt stayed PROCESSING for good.
 *
 * [withNextNonce] holds the Redisson lock `eth-hot-wallet:<address>` from
 * reading the nonce until the broadcast has answered. The nonce is the larger
 * of two: the one stored in Redis after the last send, and the chain's
 * PENDING count. A node behind a load balancer may not yet see a transaction
 * sent a second ago. The chain is ahead whenever something else sent from the
 * wallet, or Redis lost the key.
 *
 * A stored nonce that stays ahead of the chain for [CryptoProperties.Network.nonceGapAfter]
 * is a gap: a nonce whose transaction never reached the chain, and every later
 * one waits behind it. The chain's count fills it. A withdrawal that was still
 * waiting on that nonce is then provably dead and is sent again, never twice
 * (see [CryptoEthWithdrawalSender.poll]).
 */
@Component
class CryptoNonceManager(
    private val ethWeb3j: Web3j,
    private val redissonClient: RedissonClient,
    cryptoProperties: CryptoProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val config = cryptoProperties.networks.eth

    init {
        // The lock lapses after its lease whether or not the send is done, and
        // another replica may then read the same nonce. Each node call is
        // bounded by requestTimeout (Web3Config), so the lease must outlast
        // all of them, with room left for the withdrawal's own row writes.
        require(config.hotWalletLockLease > config.requestTimeout.multipliedBy(RPC_CALLS_UNDER_LOCK)) {
            "crypto.networks.eth.hot-wallet-lock-lease (${config.hotWalletLockLease}) must exceed " +
                "$RPC_CALLS_UNDER_LOCK × request-timeout (${config.requestTimeout})"
        }
    }

    /**
     * Runs [send] with the wallet's next nonce, under the wallet's cluster
     * lock. The nonce is stored as spent before [send] runs. A return means
     * the transaction may be on its way, so it stays spent. A throw means it
     * is not, and the next send gets the same nonce, or the chain's.
     *
     * Throws [IllegalStateException] without running [send] when another
     * replica holds the wallet past [CryptoProperties.Network.hotWalletLockWait]:
     * the caller's job tries again on its next tick.
     */
    fun <T> withNextNonce(
        address: String,
        send: (BigInteger) -> T,
    ): T {
        val wallet = address.lowercase()
        val lock = redissonClient.getLock("$KEY_PREFIX$wallet")

        if (!lock.tryLock(config.hotWalletLockWait.toMillis(), config.hotWalletLockLease.toMillis(), TimeUnit.MILLISECONDS)) {
            throw IllegalStateException("The hot wallet $wallet is busy on another replica; the send waits for the next tick")
        }

        try {
            val stored = redissonClient.getMap<String, String>("$KEY_PREFIX$wallet:nonce", StringCodec.INSTANCE)
            val nonce = next(wallet, stored)
            val spent = (nonce + BigInteger.ONE).toString()

            // Spent before it is sent: a send can outlive the lock's lease, and
            // the replica that takes the lapsed lock must read past it.
            stored.fastPut(NEXT, spent)

            try {
                return send(nonce)
            } catch (e: Exception) {
                // Not sent: the nonce goes back, unless a replica that took a
                // lapsed lock has already moved past it.
                stored.replace(NEXT, spent, nonce.toString())

                throw e
            }
        } finally {
            if (lock.isHeldByCurrentThread) {
                lock.unlock()
            } else {
                log.error(
                    "The hot wallet {} lock lapsed before its send finished: its lease {} is too short",
                    wallet,
                    config.hotWalletLockLease,
                )
            }
        }
    }

    private fun next(
        wallet: String,
        stored: RMap<String, String>,
    ): BigInteger {
        val chain = ethWeb3j.ethGetTransactionCount(wallet, DefaultBlockParameterName.PENDING).send().transactionCount
        val kept = stored.readAllMap()
        val next = kept[NEXT]?.toBigInteger()

        if (next == null || next <= chain) {
            if (kept.containsKey(AHEAD_SINCE)) stored.fastRemove(AHEAD_SINCE)

            return chain
        }

        val now = clock.millis()
        val since = kept[AHEAD_SINCE]?.toLong()

        if (since == null) {
            stored.fastPut(AHEAD_SINCE, now.toString())

            return next
        }

        val ahead = Duration.ofMillis(now - since)

        if (ahead < config.nonceGapAfter) return next

        log.warn(
            "Hot wallet {}: nonce {} is stored, but the chain's pending count has stayed at {} for {}. " +
                "A nonce never reached the chain; continuing from the chain's count",
            wallet,
            next,
            chain,
            ahead,
        )
        stored.fastRemove(AHEAD_SINCE)

        return chain
    }

    companion object {
        private const val KEY_PREFIX = "eth-hot-wallet:"
        private const val NEXT = "next"
        private const val AHEAD_SINCE = "aheadSince"

        /** The pending count and the broadcast: the node calls made under the lock. */
        const val RPC_CALLS_UNDER_LOCK = 2L
    }
}
