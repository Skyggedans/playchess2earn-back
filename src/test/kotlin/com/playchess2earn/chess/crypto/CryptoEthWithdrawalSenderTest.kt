package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.RedisTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.math.BigInteger

/**
 * An ETH withdrawal's transaction is recorded before it leaves, and a row is
 * sent again only once its transaction can provably never be mined (EG-514).
 *
 * The row used to be saved after eth_sendRawTransaction answered. A timeout,
 * or a replica stopping in between, left it APPROVED, and the next tick sent
 * it again on a new nonce: if the first transaction had got out, the user was
 * paid twice. Now one row is one nonce and one hash. "Dead" is the one proof
 * that its transaction can never be mined: another transaction took its nonce,
 * confirmationsRequired blocks deep, and no receipt names its hash.
 */
@Timeout(60)
class CryptoEthWithdrawalSenderTest : RedisTest() {
    private val chain = FakeEthChain()
    private val wallet = EthHotWallet(chain, redisson)

    @Test
    fun `the nonce, the hash and the signed bytes are recorded PROCESSING before the transaction leaves`() {
        var recordedOnArrival: CryptoWithdrawal? = null
        chain.onArrival = { recordedOnArrival = wallet.saves.lastOrNull() }

        val sent = wallet.sender().send(wallet.approved())
        val tx = chain.received.single()

        assertThat(recordedOnArrival).isNotNull
        assertThat(recordedOnArrival!!.status).isEqualTo(CryptoWithdrawalStatus.PROCESSING)
        assertThat(recordedOnArrival!!.txHash).isEqualTo(tx.hash)
        assertThat(recordedOnArrival!!.nonce).isEqualTo(tx.nonce.toLong())
        assertThat(recordedOnArrival!!.rawTx).isEqualTo(tx.raw)
        assertThat(recordedOnArrival!!.submittedAt).isNotNull()
        assertThat(sent.txHash).isEqualTo(tx.hash)
        assertThat(wallet.rows[5L]!!.status).isEqualTo(CryptoWithdrawalStatus.PROCESSING)
    }

    @Test
    fun `a node that refuses the transaction sends the withdrawal back to APPROVED and leaves its nonce to the next send`() {
        chain.nextBroadcast = FakeEthChain.Broadcast.REFUSED
        val sender = wallet.sender()

        assertThatThrownBy { sender.send(wallet.approved()) }.isInstanceOf(IllegalStateException::class.java)

        val back = wallet.rows[5L]!!

        assertThat(back.status).isEqualTo(CryptoWithdrawalStatus.APPROVED)
        assertThat(listOf(back.txHash, back.nonce, back.rawTx, back.submittedAt)).containsOnlyNulls()
        assertThat(wallet.saves.map { it.status })
            .containsExactly(CryptoWithdrawalStatus.PROCESSING, CryptoWithdrawalStatus.APPROVED)

        val retried = sender.send(back)

        assertThat(retried.nonce).isEqualTo(0L)
        assertThat(chain.received.map { it.nonce }).containsExactly(BigInteger.ZERO, BigInteger.ZERO)
    }

    @Test
    fun `a broadcast whose answer never came stays PROCESSING with its bytes and keeps its nonce`() {
        chain.nextBroadcast = FakeEthChain.Broadcast.POOLED_NO_ANSWER
        val sender = wallet.sender()

        val sent = sender.send(wallet.approved())

        assertThat(sent.status).isEqualTo(CryptoWithdrawalStatus.PROCESSING)
        assertThat(sent.txHash).isEqualTo(chain.received.single().hash)
        assertThat(sent.nonce).isEqualTo(0L)

        // The next send must not take nonce 0 again: the transaction may be out.
        val next = sender.send(wallet.approved(id = 6L))

        assertThat(next.nonce).isEqualTo(1L)

        chain.mine()

        assertThat(sender.poll(sent)).isEqualTo(WithdrawalSendResult.SUCCESS)
        assertThat(chain.minedTransactions().map { it.hash }).containsExactly(sent.txHash, next.txHash)
    }

    @Test
    fun `a broadcast lost before it reached the node is re-sent by the poll, the same bytes`() {
        chain.nextBroadcast = FakeEthChain.Broadcast.LOST
        val sender = wallet.sender()

        val sent = sender.send(wallet.approved())

        assertThat(sent.status).isEqualTo(CryptoWithdrawalStatus.PROCESSING)
        assertThat(chain.received).isEmpty()

        assertThat(sender.poll(sent)).isEqualTo(WithdrawalSendResult.PENDING)
        assertThat(chain.received.map { it.raw }).containsExactly(sent.rawTx)
        assertThat(chain.isPooled(sent.txHash!!)).isTrue()

        chain.mine()

        assertThat(sender.poll(sent)).isEqualTo(WithdrawalSendResult.SUCCESS)
        assertThat(wallet.payouts(sent)).isEqualTo(1)
    }

    @Test
    fun `a mined transaction completes the withdrawal, a reverted one fails it`() {
        val sender = wallet.sender()
        val paid = sender.send(wallet.approved())
        val reverted = sender.send(wallet.approved(id = 6L))
        chain.revertWhenMined(reverted.txHash!!)

        chain.mine()

        assertThat(sender.poll(paid)).isEqualTo(WithdrawalSendResult.SUCCESS)
        assertThat(sender.poll(reverted)).isEqualTo(WithdrawalSendResult.FAILED)
    }

    @Test
    fun `a transaction still in the pool is never declared dead, however far the chain moves`() {
        val sender = wallet.sender()
        val sent = sender.send(wallet.approved())
        chain.hold(sent.txHash!!)

        chain.mineEmpty(EthHotWallet.CONFIRMATIONS * 10)

        assertThat(sender.poll(sent)).isEqualTo(WithdrawalSendResult.PENDING)
        assertThat(chain.received).hasSize(1)
    }

    @Test
    fun `a transaction whose nonce another one took, confirmations deep, is dead`() {
        val sender = wallet.sender()
        val sent = sender.send(wallet.approved())

        // Another sender on the wallet signs the same nonce at a higher price:
        // ours is replaced in the pool, theirs is mined.
        val other = wallet.sendOther(BigInteger.ZERO, chain.gasPrice * BigInteger.TWO)
        chain.mine()
        chain.mineEmpty(EthHotWallet.CONFIRMATIONS)

        assertThat(chain.minedTransactions().map { it.hash }).containsExactly(other)
        assertThat(sender.poll(sent)).isEqualTo(WithdrawalSendResult.DEAD)
    }

    @Test
    fun `a nonce taken fewer than confirmations deep is not proof yet`() {
        val sender = wallet.sender()
        val sent = sender.send(wallet.approved())

        wallet.sendOther(BigInteger.ZERO, chain.gasPrice * BigInteger.TWO)
        chain.mine()
        chain.mineEmpty(EthHotWallet.CONFIRMATIONS - 1)

        assertThat(sender.poll(sent)).isEqualTo(WithdrawalSendResult.PENDING)
    }

    @Test
    fun `a transaction dropped from the pool whose nonce is still free is sent again, never declared dead`() {
        val sender = wallet.sender()
        val sent = sender.send(wallet.approved())
        chain.drop(sent.txHash!!)
        chain.mineEmpty(EthHotWallet.CONFIRMATIONS * 10)

        assertThat(sender.poll(sent)).isEqualTo(WithdrawalSendResult.PENDING)
        assertThat(chain.isPooled(sent.txHash!!)).isTrue()
        assertThat(chain.received.map { it.raw }).containsExactly(sent.rawTx, sent.rawTx)
    }

    @Test
    fun `a row sent before its nonce was recorded is never declared dead`() {
        val sender = wallet.sender()
        val sent = sender.send(wallet.approved())
        val legacy = sent.copy(nonce = null, rawTx = null)

        wallet.sendOther(BigInteger.ZERO, chain.gasPrice * BigInteger.TWO)
        chain.mine()
        chain.mineEmpty(EthHotWallet.CONFIRMATIONS * 2)

        assertThat(sender.poll(legacy)).isEqualTo(WithdrawalSendResult.PENDING)
    }
}
