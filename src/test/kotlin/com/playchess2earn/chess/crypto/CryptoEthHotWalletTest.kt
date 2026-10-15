package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.money.MoneyService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The hot wallet as two replicas use it (EG-514): the sweep's gas top-up on
 * one, a withdrawal on the other, one Redis and one chain between them.
 */
@Timeout(60)
class CryptoEthHotWalletTest : RedisTest() {
    private val chain = FakeEthChain()
    private val wallet = EthHotWallet(chain, redisson)
    private val executor = Executors.newFixedThreadPool(4)

    @AfterEach
    fun stop() {
        executor.shutdownNow()
    }

    private fun <T> nn(value: T?): T = value as T

    private fun deposit() =
        CryptoDeposit(
            id = 7L,
            user = EthHotWallet.USER,
            address =
                CryptoAddress(
                    id = 3L,
                    user = EthHotWallet.USER,
                    network = CryptoNetwork.ETH,
                    address = DEPOSIT_ADDRESS,
                    derivationIndex = 1L,
                    derivationPath = "m/44'/60'/0'/0/1",
                ),
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            txHash = "0xdeposit",
            logIndex = 0,
            amount = BigDecimal("50"),
            amountUsd = BigDecimal("50"),
            status = CryptoDepositStatus.CREDITED,
        )

    @Test
    fun `a withdrawal and a gas top-up sent at once from two replicas get different nonces and are both mined`() {
        val deposits = mock(CryptoDepositRepository::class.java)
        val gasTxHash = AtomicReference<String>()
        given(deposits.save(nn(any(CryptoDeposit::class.java)))).willAnswer {
            it.getArgument<CryptoDeposit>(0).also { saved -> gasTxHash.set(saved.gasTxHash) }
        }
        chain.tokenBalance = BigInteger.valueOf(50_000_000)

        // The first transaction to reach the node waits there half a second:
        // long enough for the other replica to read a nonce, if it may.
        val first = AtomicBoolean(true)
        chain.onArrival = { if (first.getAndSet(false)) Thread.sleep(500) }

        val withdrawals = wallet.sender(wallet.nonces())
        val sweep = wallet.sweeper(wallet.nonces(), deposits)
        val start = CountDownLatch(1)

        val withdrawal =
            executor.submit(
                Callable {
                    start.await()
                    withdrawals.send(wallet.approved())
                },
            )
        val topUp =
            executor.submit(
                Callable {
                    start.await()
                    sweep.sweep(deposit())
                },
            )
        start.countDown()

        val sent = withdrawal.get(30, TimeUnit.SECONDS)
        topUp.get(30, TimeUnit.SECONDS)

        val mined = chain.mine()

        assertThat(mined.map { it.nonce }).containsExactlyInAnyOrder(BigInteger.ZERO, BigInteger.ONE)
        assertThat(mined.map { it.hash }).containsExactlyInAnyOrder(sent.txHash, gasTxHash.get())
    }

    @Test
    fun `a withdrawal knocked out by a same-nonce transaction is sent again and paid exactly once`() {
        val moneyService = mock(MoneyService::class.java)
        val registry = SimpleMeterRegistry()
        val pauses = mock(AutoWithdrawalPauseService::class.java)
        val processor =
            CryptoWithdrawalProcessor(
                listOf(wallet.sender()),
                wallet.repository,
                CryptoWithdrawalSettlement(wallet.repository, moneyService, pauses, wallet.properties, registry),
                moneyService,
                pauses,
                wallet.properties,
                registry,
            )
        val withdrawal = wallet.approved()

        processor.process(CryptoNetwork.ETH)

        assertThat(wallet.rows[5L]!!.status).isEqualTo(CryptoWithdrawalStatus.PROCESSING)

        // The collision EG-514 is about: another replica signs the same nonce,
        // and its transaction is the one mined.
        wallet.sendOther(BigInteger.ZERO, chain.gasPrice * BigInteger.TWO)
        chain.mine()
        chain.mineEmpty(EthHotWallet.CONFIRMATIONS)

        processor.process(CryptoNetwork.ETH)

        assertThat(wallet.rows[5L]!!.status).isEqualTo(CryptoWithdrawalStatus.APPROVED)
        assertThat(wallet.rows[5L]!!.resendCount).isEqualTo(1)

        processor.process(CryptoNetwork.ETH)

        assertThat(wallet.rows[5L]!!.nonce).isEqualTo(1L)

        chain.mine()
        processor.process(CryptoNetwork.ETH)

        assertThat(wallet.rows[5L]!!.status).isEqualTo(CryptoWithdrawalStatus.COMPLETED)
        assertThat(wallet.payouts(withdrawal)).isEqualTo(1)
        verify(moneyService, times(1)).settleWithdrawal(EthHotWallet.USER, BigDecimal("100"), "5")
        verify(moneyService, never()).releaseWithdrawal(EthHotWallet.USER, BigDecimal("100"))
        assertThat(registry.counter("pc2e.crypto.withdrawals.dead", "outcome", "resent").count()).isEqualTo(1.0)
    }

    companion object {
        const val DEPOSIT_ADDRESS = "0x3C44CdDdB6a900fa2b585dd299e03d12FA4293BC"
    }
}
