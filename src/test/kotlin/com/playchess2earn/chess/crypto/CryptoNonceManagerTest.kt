package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.RedisTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.math.BigInteger
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The hot wallet's nonce is one sequence for the whole cluster (EG-514).
 *
 * The sweep's gas top-ups and the withdrawals both send from the hot wallet,
 * under different ShedLock names, so on two replicas they run at once. A
 * counter per JVM handed both replicas the same nonce: one transaction was
 * mined, the other refused or replaced. Each "replica" here is its own
 * [CryptoNonceManager] on one Redis and one chain.
 */
@Timeout(60)
class CryptoNonceManagerTest : RedisTest() {
    private val chain = FakeEthChain()
    private val executor = Executors.newFixedThreadPool(16)

    @AfterEach
    fun stop() {
        executor.shutdownNow()
    }

    private fun replica(
        clock: Clock = Clock.systemUTC(),
        lockWait: Duration = Duration.ofSeconds(30),
        lease: Duration = Duration.ofSeconds(60),
        requestTimeout: Duration = Duration.ofSeconds(10),
    ) = CryptoNonceManager(
        chain.web3j,
        redisson,
        CryptoProperties(
            networks =
                CryptoProperties.Networks(
                    eth =
                        CryptoProperties.Network(
                            requestTimeout = requestTimeout,
                            hotWalletLockWait = lockWait,
                            hotWalletLockLease = lease,
                            nonceGapAfter = Duration.ofMinutes(10),
                        ),
                ),
        ),
        clock,
    )

    private fun nonces(vararg values: Long) = values.map(BigInteger::valueOf)

    @Test
    fun `two replicas hand out 200 nonces at once with no repeat and no gap`() {
        chain.latency = Duration.ofMillis(1)
        val replicas = listOf(replica(), replica())

        val handed =
            (0 until 200)
                .map { i -> executor.submit(Callable { replicas[i % 2].withNextNonce(HOT) { it } }) }
                .map { it.get(50, TimeUnit.SECONDS) }

        assertThat(handed.sorted()).containsExactlyElementsOf((0L until 200L).map(BigInteger::valueOf))
    }

    @Test
    fun `a replica waits for the wallet while the other one's transaction is on its way`() {
        val first = replica()
        val second = replica()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)

        val sending =
            executor.submit(
                Callable {
                    first.withNextNonce(HOT) { nonce ->
                        inside.countDown()
                        release.await()
                        nonce
                    }
                },
            )
        inside.await()

        val waiting = executor.submit(Callable { second.withNextNonce(HOT) { it } })
        Thread.sleep(300)

        assertThat(waiting.isDone).isFalse()

        release.countDown()

        assertThat(listOf(sending.get(), waiting.get())).isEqualTo(nonces(0, 1))
    }

    @Test
    fun `a replica that cannot get the wallet within the wait gives up and sends nothing`() {
        val first = replica()
        val second = replica(lockWait = Duration.ofMillis(200))
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)

        val sending =
            executor.submit(
                Callable {
                    first.withNextNonce(HOT) { nonce ->
                        inside.countDown()
                        release.await()
                        nonce
                    }
                },
            )
        inside.await()

        var sent = false

        assertThatThrownBy { second.withNextNonce(HOT) { sent = true } }.isInstanceOf(IllegalStateException::class.java)
        assertThat(sent).isFalse()

        release.countDown()

        assertThat(sending.get()).isEqualTo(BigInteger.ZERO)
    }

    @Test
    fun `a replica that takes the wallet after a lease lapsed mid-send never reuses that send's nonce`() {
        // A send outlived its lease: a GC pause, a database that would not
        // answer. The other replica takes the lock while the first is still
        // on the wire, and the chain does not show the first yet.
        val slow = replica(lease = Duration.ofMillis(500), requestTimeout = Duration.ofMillis(100))
        val other = replica()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)

        val sending =
            executor.submit(
                Callable {
                    slow.withNextNonce(HOT) { nonce ->
                        inside.countDown()
                        release.await()
                        nonce
                    }
                },
            )
        inside.await()
        Thread.sleep(800)

        val meanwhile = listOf(other.withNextNonce(HOT) { it }, other.withNextNonce(HOT) { it })
        release.countDown()

        assertThat(sending.get()).isEqualTo(BigInteger.ZERO)
        assertThat(meanwhile).isEqualTo(nonces(1, 2))
        assertThat(other.withNextNonce(HOT) { it }).isEqualTo(BigInteger.valueOf(3))
    }

    @Test
    fun `a node that has not seen the last send yet cannot make a replica reuse its nonce`() {
        // Behind a load balancer, the node that answers the next count may
        // not have the transaction sent a second ago.
        chain.pendingCount = { BigInteger.ZERO }
        val a = replica()
        val b = replica()

        val handed = listOf(a, b, a, b, b, a).map { it.withNextNonce(HOT) { nonce -> nonce } }

        assertThat(handed).isEqualTo(nonces(0, 1, 2, 3, 4, 5))
    }

    @Test
    fun `the chain's count wins over a stored nonce it has passed`() {
        // Something else sent from the wallet (an operator, a replica still on
        // the old build), or Redis lost the key.
        val a = replica()
        val b = replica()

        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.ZERO)

        chain.pendingCount = { BigInteger.TEN }

        assertThat(b.withNextNonce(HOT) { it }).isEqualTo(BigInteger.TEN)
        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.valueOf(11))
    }

    @Test
    fun `a send that throws leaves its nonce to the next send`() {
        val a = replica()
        val b = replica()

        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.ZERO)
        assertThatThrownBy { b.withNextNonce(HOT) { throw IllegalStateException("refused by the node") } }
            .hasMessage("refused by the node")

        assertThat(b.withNextNonce(HOT) { it }).isEqualTo(BigInteger.ONE)
        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.TWO)
    }

    @Test
    fun `the address is one wallet whatever its case`() {
        val a = replica()
        val b = replica()

        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.ZERO)
        assertThat(b.withNextNonce(HOT.lowercase()) { it }).isEqualTo(BigInteger.ONE)
    }

    @Test
    fun `a stored nonce the chain never catches up with is taken for a gap after nonce-gap-after`() {
        // Nothing here reaches the chain, so its pending count stays at 0
        // while the stored nonce climbs: the shape of a transaction that was
        // answered and then evicted, or a replica that stopped between
        // storing and sending. Past the window the chain's count fills it.
        val clock = MutableClock(Instant.parse("2026-10-11T12:00:00Z"))
        val a = replica(clock)

        assertThat((1..3).map { a.withNextNonce(HOT) { nonce -> nonce } }).isEqualTo(nonces(0, 1, 2))

        clock.advance(Duration.ofMinutes(9))

        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.valueOf(3))

        clock.advance(Duration.ofMinutes(2))

        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.ZERO)
        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.ONE)
    }

    @Test
    fun `a stored nonce the chain catches up with is never taken for a gap`() {
        val clock = MutableClock(Instant.parse("2026-10-11T12:00:00Z"))
        val a = replica(clock)

        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.ZERO)
        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.ONE)

        // The node catches up with both sends, then lags again on the next.
        chain.pendingCount = { BigInteger.TWO }
        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.TWO)

        chain.pendingCount = { BigInteger.TWO }
        clock.advance(Duration.ofMinutes(11))

        assertThat(a.withNextNonce(HOT) { it }).isEqualTo(BigInteger.valueOf(3))
    }

    @Test
    fun `refuses a lease that the node calls made under the lock could outlast`() {
        assertThatThrownBy { replica(lease = Duration.ofSeconds(20), requestTimeout = Duration.ofSeconds(10)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    private class MutableClock(
        private var now: Instant,
    ) : Clock() {
        fun advance(by: Duration) {
            now += by
        }

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }

    companion object {
        /** Anvil's first account: a well-known test key, never a real wallet. */
        const val HOT = "0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266"
    }
}
