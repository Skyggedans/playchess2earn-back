package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.schedulers.CryptoAutoWithdrawalSchedule
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class CryptoAutoWithdrawalScheduleTest {
    private val service = mock(CryptoAutoWithdrawalService::class.java)
    private val schedule = CryptoAutoWithdrawalSchedule(service)

    @Test
    fun `one user's failure does not stop the batch`() {
        // A hold, a spent daily limit or a transport error must not cost every
        // other user their payout for the hour.
        given(service.findAllEnabledIds()).willReturn(listOf(1L, 2L))
        willThrow(RuntimeException("boom")).given(service).fileFor(1L)

        schedule.file()

        verify(service).fileFor(2L)
    }

    @Test
    fun `an empty batch files nothing and does not throw`() {
        given(service.findAllEnabledIds()).willReturn(emptyList())

        schedule.file()

        verify(service, org.mockito.Mockito.never()).fileFor(org.mockito.ArgumentMatchers.anyLong())
    }
}
