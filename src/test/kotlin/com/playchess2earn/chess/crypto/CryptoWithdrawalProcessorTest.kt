package com.playchess2earn.chess.crypto

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.slf4j.LoggerFactory
import java.math.BigDecimal

/**
 * `fail` is the one path in the whole withdrawal lifecycle with no human in
 * it: an on-chain revert refunds the reserve on its own, driven by a
 * scheduled poll. Without asking the pause service to stop the instruction
 * that filed it, that reserve — the scheduler's whole idempotency key —
 * simply resets, and the next tick broadcasts the identical request to the
 * identical failing address again. Forever, burning gas on every revert.
 */
class CryptoWithdrawalProcessorTest {
    private val cryptoWithdrawalRepository = mock(CryptoWithdrawalRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val autoWithdrawalPauseService = mock(AutoWithdrawalPauseService::class.java)
    private val sender = mock(CryptoWithdrawalSender::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun processing(filedByAutoWithdrawal: Boolean) =
        CryptoWithdrawal(
            id = 5L,
            user = user,
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            toAddress = "0xdest",
            amount = BigDecimal("100"),
            amountUsd = BigDecimal("100"),
            feeUsd = BigDecimal("1"),
            totalChargeUsd = BigDecimal("100"),
            netAmount = BigDecimal("99"),
            status = CryptoWithdrawalStatus.PROCESSING,
            txHash = "0xhash",
            filedByAutoWithdrawal = filedByAutoWithdrawal,
        )

    private val registry = SimpleMeterRegistry()

    private fun processor() =
        CryptoWithdrawalProcessor(
            listOf(sender),
            cryptoWithdrawalRepository,
            moneyService,
            autoWithdrawalPauseService,
            CryptoProperties(),
            registry,
        )

    private fun stubEmptyApproved() {
        given(sender.network).willReturn(CryptoNetwork.ETH)
        given(cryptoWithdrawalRepository.findAllByStatusOrderByCreatedAtAscIdAsc(CryptoWithdrawalStatus.APPROVED)).willReturn(emptyList())
        given(cryptoWithdrawalRepository.save(nn(any(CryptoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoWithdrawal>(0) }
    }

    @Test
    fun `a failed send releases the hold and asks the pause service to stop the instruction that filed it`() {
        stubEmptyApproved()

        val withdrawal = processing(filedByAutoWithdrawal = true)
        given(cryptoWithdrawalRepository.findAllByStatus(CryptoWithdrawalStatus.PROCESSING)).willReturn(listOf(withdrawal))
        given(sender.poll(withdrawal)).willReturn(WithdrawalSendResult.FAILED)

        processor().process(CryptoNetwork.ETH)

        verify(moneyService).releaseWithdrawal(user, BigDecimal("100"))

        val captor = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)
        verify(cryptoWithdrawalRepository).save(captor.capture())
        assertThat(captor.value.status).isEqualTo(CryptoWithdrawalStatus.FAILED)

        verify(autoWithdrawalPauseService).pauseIfAutoFiled(captor.value, failed = true)
    }

    @Test
    fun `a failed send for a manually-submitted withdrawal still calls the pause service, which is where the no-op lives`() {
        // filedByAutoWithdrawal defaults to false: a human typed this request,
        // so pausing an instruction does not apply. AutoWithdrawalPauseServiceTest
        // proves that call is a no-op for it; this only guards fail() itself
        // from growing a shortcut that skips the call for a manual row.
        stubEmptyApproved()

        val withdrawal = processing(filedByAutoWithdrawal = false)
        given(cryptoWithdrawalRepository.findAllByStatus(CryptoWithdrawalStatus.PROCESSING)).willReturn(listOf(withdrawal))
        given(sender.poll(withdrawal)).willReturn(WithdrawalSendResult.FAILED)

        processor().process(CryptoNetwork.ETH)

        val captor = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)
        verify(cryptoWithdrawalRepository).save(captor.capture())

        verify(autoWithdrawalPauseService).pauseIfAutoFiled(captor.value, failed = true)
    }

    @Test
    fun `a completed send never touches the pause service`() {
        stubEmptyApproved()

        val withdrawal = processing(filedByAutoWithdrawal = true)
        given(cryptoWithdrawalRepository.findAllByStatus(CryptoWithdrawalStatus.PROCESSING)).willReturn(listOf(withdrawal))
        given(sender.poll(withdrawal)).willReturn(WithdrawalSendResult.SUCCESS)

        processor().process(CryptoNetwork.ETH)

        verify(moneyService).settleWithdrawal(user, BigDecimal("100"), "5")
        verify(autoWithdrawalPauseService, never())
            .pauseIfAutoFiled(nn(any(CryptoWithdrawal::class.java)), anyBoolean())
    }

    private fun dead(resendCount: Int) =
        processing(filedByAutoWithdrawal = false).copy(
            nonce = 4L,
            rawTx = "0xsigned",
            resendCount = resendCount,
            submittedAt = java.util.Date(),
        )

    @Test
    fun `a dead transaction sends the withdrawal again on a new nonce, and nothing moves on the ledger`() {
        // EG-514: another transaction took its nonce, so its own can never be
        // mined. Nothing left the hot wallet for it: the hold stays, and the
        // next tick sends it again.
        stubEmptyApproved()

        val withdrawal = dead(resendCount = 0)
        given(cryptoWithdrawalRepository.findAllByStatus(CryptoWithdrawalStatus.PROCESSING)).willReturn(listOf(withdrawal))
        given(sender.poll(withdrawal)).willReturn(WithdrawalSendResult.DEAD)

        processor().process(CryptoNetwork.ETH)

        val captor = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)
        verify(cryptoWithdrawalRepository).save(captor.capture())
        val again = captor.value

        assertThat(again.status).isEqualTo(CryptoWithdrawalStatus.APPROVED)
        assertThat(again.resendCount).isEqualTo(1)
        assertThat(listOf(again.txHash, again.nonce, again.rawTx, again.submittedAt)).containsOnlyNulls()
        assertThat(registry.counter("pc2e.crypto.withdrawals.dead", "outcome", "resent").count()).isEqualTo(1.0)
        verifyNoInteractions(moneyService, autoWithdrawalPauseService)
    }

    @Test
    fun `after max-resends a dead transaction sends the withdrawal back to an admin instead`() {
        stubEmptyApproved()

        val withdrawal = dead(resendCount = 3).copy(autoApproveAfter = java.util.Date(0))
        given(cryptoWithdrawalRepository.findAllByStatus(CryptoWithdrawalStatus.PROCESSING)).willReturn(listOf(withdrawal))
        given(sender.poll(withdrawal)).willReturn(WithdrawalSendResult.DEAD)

        processor().process(CryptoNetwork.ETH)

        val captor = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)
        verify(cryptoWithdrawalRepository).save(captor.capture())
        val held = captor.value

        // REQUESTED with a hold reason and no clock: it waits for a human,
        // and the expired-hold sweep cannot approve it by itself.
        assertThat(held.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertThat(held.holdReason).isNotBlank()
        assertThat(held.autoApproveAfter).isNull()
        assertThat(held.resendCount).isEqualTo(3)
        assertThat(listOf(held.txHash, held.nonce, held.rawTx, held.submittedAt)).containsOnlyNulls()
        assertThat(registry.counter("pc2e.crypto.withdrawals.dead", "outcome", "held").count()).isEqualTo(1.0)
        verifyNoInteractions(moneyService, autoWithdrawalPauseService)
    }

    @Test
    fun `approved withdrawals are sent oldest first`() {
        // Ids come from per-replica blocks (EG-513), so the newer request can
        // carry the lower id: the order is the time each was filed.
        given(sender.network).willReturn(CryptoNetwork.ETH)
        val older = processing(filedByAutoWithdrawal = false).copy(status = CryptoWithdrawalStatus.APPROVED, txHash = null)
        val newer =
            CryptoWithdrawal(
                id = 4L,
                user = user,
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0xdest",
                amount = BigDecimal("10"),
                amountUsd = BigDecimal("10"),
                feeUsd = BigDecimal("1"),
                totalChargeUsd = BigDecimal("10"),
                netAmount = BigDecimal("9"),
                status = CryptoWithdrawalStatus.APPROVED,
            )
        given(cryptoWithdrawalRepository.findAllByStatus(CryptoWithdrawalStatus.APPROVED)).willReturn(listOf(newer, older))
        given(cryptoWithdrawalRepository.findAllByStatusOrderByCreatedAtAscIdAsc(CryptoWithdrawalStatus.APPROVED))
            .willReturn(listOf(older, newer))
        given(sender.send(nn(any(CryptoWithdrawal::class.java)))).willAnswer { it.getArgument<CryptoWithdrawal>(0) }

        processor().process(CryptoNetwork.ETH)

        val sends = inOrder(sender)
        sends.verify(sender).send(older)
        sends.verify(sender).send(newer)
        verify(sender, times(2)).send(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `a withdrawal that stopped being approved is skipped, not logged as a failed send to retry`() {
        // Rejected after this tick listed it: the sender claimed nothing and
        // sent nothing, and there is nothing to try again.
        stubEmptyApproved()
        val rejected = processing(filedByAutoWithdrawal = false).copy(status = CryptoWithdrawalStatus.APPROVED, txHash = null)
        given(cryptoWithdrawalRepository.findAllByStatusOrderByCreatedAtAscIdAsc(CryptoWithdrawalStatus.APPROVED))
            .willReturn(listOf(rejected))
        given(sender.send(rejected)).willThrow(WithdrawalNoLongerApprovedException(5L))

        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val logger = LoggerFactory.getLogger(CryptoWithdrawalProcessor::class.java) as Logger
        logger.addAppender(appender)

        try {
            processor().process(CryptoNetwork.ETH)
        } finally {
            logger.detachAppender(appender)
        }

        assertThat(appender.list.filter { it.level == Level.WARN }).`as`("warnings").isEmpty()
        assertThat(appender.list.filter { it.level == Level.INFO }.map { it.formattedMessage })
            .singleElement()
            .satisfies({ assertThat(it).contains("Withdrawal 5", "no longer approved", "skipped") })
    }

    @Test
    fun `a pending transaction is left exactly as it is`() {
        stubEmptyApproved()

        val withdrawal = dead(resendCount = 0)
        given(cryptoWithdrawalRepository.findAllByStatus(CryptoWithdrawalStatus.PROCESSING)).willReturn(listOf(withdrawal))
        given(sender.poll(withdrawal)).willReturn(WithdrawalSendResult.PENDING)

        processor().process(CryptoNetwork.ETH)

        verify(cryptoWithdrawalRepository, never()).save(nn(any(CryptoWithdrawal::class.java)))
        verifyNoInteractions(moneyService, autoWithdrawalPauseService)
    }
}
