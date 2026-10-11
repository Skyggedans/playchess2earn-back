package com.playchess2earn.chess.crypto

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
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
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

    private fun processor() =
        CryptoWithdrawalProcessor(
            listOf(sender),
            cryptoWithdrawalRepository,
            moneyService,
            autoWithdrawalPauseService,
            CryptoProperties(),
            SimpleMeterRegistry(),
        )

    private fun stubEmptyApproved() {
        given(sender.network).willReturn(CryptoNetwork.ETH)
        given(cryptoWithdrawalRepository.findAllByStatus(CryptoWithdrawalStatus.APPROVED)).willReturn(emptyList())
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
}
