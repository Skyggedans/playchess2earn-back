package com.playchess2earn.chess.referral

import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify


class ReferralAdapterTest {

    private val referralService = mock(ReferralService::class.java)
    private val adapter = ReferralAdapter(referralService)

    @Test
    fun paidGameFinishedDelegatesToTheService() {
        adapter.recordPaidGameFinished(42L)

        verify(referralService).recordPaidGameFinished(42L)
    }
}
