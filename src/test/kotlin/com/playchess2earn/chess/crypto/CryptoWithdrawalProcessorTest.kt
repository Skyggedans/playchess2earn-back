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
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.slf4j.LoggerFactory
import java.math.BigDecimal

/**
 * The processor polls each broadcast withdrawal out of any transaction — a
 * node's answer can take seconds, and no row lock may be held across it — and
 * hands what the chain said to [CryptoWithdrawalSettlement], naming the
 * transaction the poll looked at (EG-582). The money and the status move
 * there, together, under the row's lock; CryptoWithdrawalSettlementTest covers
 * what each outcome does to them. Here: that each outcome reaches it, and that
 * the processor moves nothing itself.
 */
class CryptoWithdrawalProcessorTest {
    private val cryptoWithdrawalRepository = mock(CryptoWithdrawalRepository::class.java)
    private val settlement = mock(CryptoWithdrawalSettlement::class.java)
    private val sender = mock(CryptoWithdrawalSender::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun processing() =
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
            nonce = 4L,
            rawTx = "0xsigned",
            submittedAt = java.util.Date(),
        )

    private fun processor() =
        CryptoWithdrawalProcessor(
            listOf(sender),
            cryptoWithdrawalRepository,
            settlement,
            mock(MoneyService::class.java),
            mock(AutoWithdrawalPauseService::class.java),
            CryptoProperties(),
            SimpleMeterRegistry(),
        )

    private fun stubEmptyApproved() {
        given(sender.network).willReturn(CryptoNetwork.ETH)
        given(cryptoWithdrawalRepository.findAllByStatusOrderByCreatedAtAscIdAsc(CryptoWithdrawalStatus.APPROVED)).willReturn(emptyList())
        given(cryptoWithdrawalRepository.save(nn(any(CryptoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoWithdrawal>(0) }
    }

    /** One PROCESSING withdrawal whose poll says [outcome]. */
    private fun polled(outcome: WithdrawalSendResult) {
        stubEmptyApproved()

        val withdrawal = processing()
        given(cryptoWithdrawalRepository.findAllByStatus(CryptoWithdrawalStatus.PROCESSING)).willReturn(listOf(withdrawal))
        given(sender.poll(withdrawal)).willReturn(outcome)
    }

    @Test
    fun `a mined transaction is handed to the settlement as the completion of the transaction the poll looked at`() {
        polled(WithdrawalSendResult.SUCCESS)
        given(settlement.complete(5L, "0xhash")).willReturn(true)

        processor().process(CryptoNetwork.ETH)

        verify(settlement).complete(5L, "0xhash")
        verifyNoMoreInteractions(settlement)
        verify(cryptoWithdrawalRepository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `a reverted transaction is handed to the settlement as a failure of the transaction the poll looked at`() {
        polled(WithdrawalSendResult.FAILED)
        given(settlement.fail(5L, "0xhash")).willReturn(true)

        processor().process(CryptoNetwork.ETH)

        verify(settlement).fail(5L, "0xhash")
        verifyNoMoreInteractions(settlement)
        verify(cryptoWithdrawalRepository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `a transaction that can never be mined is handed to the settlement to send the withdrawal again`() {
        // EG-514: another transaction took its nonce.
        polled(WithdrawalSendResult.DEAD)
        given(settlement.resend(5L, "0xhash")).willReturn(true)

        processor().process(CryptoNetwork.ETH)

        verify(settlement).resend(5L, "0xhash")
        verifyNoMoreInteractions(settlement)
        verify(cryptoWithdrawalRepository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `an outcome the settlement finds already applied is a skip, not a failed poll`() {
        // The row no longer names that transaction as PROCESSING: what the
        // poll found was applied before, and nothing moved this time.
        polled(WithdrawalSendResult.SUCCESS)
        given(settlement.complete(5L, "0xhash")).willReturn(false)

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
            .satisfies({ assertThat(it).contains("Withdrawal 5", "skipped", "0xhash") })
    }

    @Test
    fun `approved withdrawals are sent oldest first`() {
        // Ids come from per-replica blocks (EG-513), so the newer request can
        // carry the lower id: the order is the time each was filed.
        given(sender.network).willReturn(CryptoNetwork.ETH)
        val older = processing().copy(status = CryptoWithdrawalStatus.APPROVED, txHash = null)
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
        val rejected = processing().copy(status = CryptoWithdrawalStatus.APPROVED, txHash = null)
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
        polled(WithdrawalSendResult.PENDING)

        processor().process(CryptoNetwork.ETH)

        verify(cryptoWithdrawalRepository, never()).save(nn(any(CryptoWithdrawal::class.java)))
        verifyNoInteractions(settlement)
    }
}
