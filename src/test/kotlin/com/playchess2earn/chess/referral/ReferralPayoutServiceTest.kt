package com.playchess2earn.chess.referral

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.util.Date
import java.util.Optional

class ReferralPayoutServiceTest {
    private val referralRepository = mock(ReferralRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val service = ReferralPayoutService(referralRepository, moneyService)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun referral(
        status: ReferralStatus = ReferralStatus.ACTIVE,
        credited: Boolean = false,
    ) = Referral(
        id = 10L,
        referrer = user(1L),
        invitee = user(2L),
        code = "WINGED004",
        status = status,
        rewardAmount = BigDecimal("5.00"),
        friendBonusAmount = BigDecimal("3.00"),
        creditedAt = if (credited) Date() else null,
    )

    @Test
    fun `credits the referrer reward and the invitee bonus, then stamps creditedAt`() {
        given(referralRepository.findById(10L)).willReturn(Optional.of(referral()))
        given(referralRepository.save(nn(any(Referral::class.java)))).willAnswer { it.getArgument(0) }

        service.creditReferral(10L)

        val users = ArgumentCaptor.forClass(User::class.java)
        val amounts = ArgumentCaptor.forClass(BigDecimal::class.java)
        verify(moneyService, times(2)).credit(
            nn(users.capture()),
            nn(amounts.capture()),
            nn(eq(BalanceTxType.REFERRAL_BONUS)),
            nn(eq("Referral")),
            nn(eq("10")),
        )
        assertThat(users.allValues.map { it.id }).containsExactly(1L, 2L)
        assertThat(amounts.allValues.map { it.toPlainString() }).containsExactly("5.00", "3.00")

        val saved = ArgumentCaptor.forClass(Referral::class.java)
        verify(referralRepository).save(nn(saved.capture()))
        assertThat(saved.value.creditedAt).isNotNull()
    }

    @Test
    fun `does nothing for an already-credited referral`() {
        given(referralRepository.findById(10L)).willReturn(Optional.of(referral(credited = true)))

        service.creditReferral(10L)

        verify(moneyService, never()).credit(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(any(BalanceTxType::class.java)),
            nn(any(String::class.java)),
            nn(any(String::class.java)),
        )
        verify(referralRepository, never()).save(nn(any(Referral::class.java)))
    }
}
