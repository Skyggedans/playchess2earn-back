package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.schedulers.CryptoAutoWithdrawalSchedule
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class CryptoAutoWithdrawalScheduleTest {
    private val service = mock(CryptoAutoWithdrawalService::class.java)
    private val cryptoProperties = CryptoProperties()
    private val schedule = CryptoAutoWithdrawalSchedule(service, cryptoProperties)

    @Test
    fun `one user's failure does not stop the batch`() {
        // A hold, a spent daily limit or a transport error must not cost every
        // other user their payout for the hour.
        given(service.findAllEnabledIds()).willReturn(listOf(1L, 2L))
        willThrow(RuntimeException("boom")).given(service).fileFor(1L)

        schedule.file()

        verify(service).fileFor(1L)
        verify(service).fileFor(2L)
    }

    @Test
    fun `every listed id is filed`() {
        given(service.findAllEnabledIds()).willReturn(listOf(1L, 2L, 3L))

        schedule.file()

        verify(service).fileFor(1L)
        verify(service).fileFor(2L)
        verify(service).fileFor(3L)
    }

    @Test
    fun `withdrawals disabled means the batch does nothing`() {
        val disabled =
            CryptoAutoWithdrawalSchedule(
                service,
                CryptoProperties(withdrawal = CryptoProperties.Withdrawal(enabled = false)),
            )

        // Stubbed non-empty so a regression that drops the guard would actually
        // list and file something, and the verifications below would catch it.
        given(service.findAllEnabledIds()).willReturn(listOf(1L))

        disabled.file()

        verify(service, never()).findAllEnabledIds()
        verify(service, never()).fileFor(anyLong())
    }

    @Test
    fun `auto-withdrawal's own flag stops the batch without touching manual withdrawals`() {
        // The only other lever (withdrawal.enabled) also stops every manual
        // withdrawal — a bigger hammer than an operator chasing one runaway
        // standing instruction should have to reach for. This is the one that
        // stops just this batch: withdrawal itself stays enabled.
        val disabled =
            CryptoAutoWithdrawalSchedule(
                service,
                CryptoProperties(autoWithdrawal = CryptoProperties.AutoWithdrawal(enabled = false)),
            )

        given(service.findAllEnabledIds()).willReturn(listOf(1L))

        disabled.file()

        verify(service, never()).findAllEnabledIds()
        verify(service, never()).fileFor(anyLong())
    }
}
