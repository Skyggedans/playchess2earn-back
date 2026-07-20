package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.util.Date
import java.util.Optional

class CryptoWithdrawalServiceTest {
    private val cryptoWithdrawalRepository = mock(CryptoWithdrawalRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun request(amount: String) =
        CryptoWithdrawalRequestDto(
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            toAddress = "0xdest",
            amount = BigDecimal(amount),
        )

    private fun withdrawal(
        id: Long,
        status: CryptoWithdrawalStatus,
    ) = CryptoWithdrawal(
        id = id,
        user = user,
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        toAddress = "0xdest",
        amount = BigDecimal("100"),
        amountUsd = BigDecimal("100"),
        feeUsd = BigDecimal("1"),
        totalChargeUsd = BigDecimal("101"),
        status = status,
    )

    private fun service(
        autoApprove: String = "0",
        dailyLimit: String = "1000",
    ): CryptoWithdrawalService {
        given(cryptoWithdrawalRepository.save(nn(any(CryptoWithdrawal::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoWithdrawal>(0) }
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal.ZERO)

        val properties =
            CryptoProperties(
                networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
                withdrawal =
                    CryptoProperties.Withdrawal(
                        enabled = true,
                        autoApproveThresholdUsd = BigDecimal(autoApprove),
                        dailyLimitUsd = BigDecimal(dailyLimit),
                        feeUsd = BigDecimal("1.00"),
                    ),
            )
        return CryptoWithdrawalService(properties, cryptoWithdrawalRepository, moneyService)
    }

    @Test
    fun `create reserves the amount plus fee and leaves it for manual approval`() {
        val result = service(autoApprove = "0").create(user, request("100"))

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertThat(result.totalChargeUsd).isEqualByComparingTo("101.00")

        val held = ArgumentCaptor.forClass(BigDecimal::class.java)
        verify(moneyService).reserveForWithdrawal(nn(any(User::class.java)), nn(held.capture()))
        assertThat(held.value).isEqualByComparingTo("101.00")
    }

    @Test
    fun `create auto-approves below the threshold`() {
        assertThat(service(autoApprove = "500").create(user, request("100")).status)
            .isEqualTo(CryptoWithdrawalStatus.APPROVED)
    }

    @Test
    fun `create rejects when the daily limit would be breached`() {
        val service = service(dailyLimit = "1000")
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal("999"))

        assertThatThrownBy { service.create(user, request("5")) }
            .isInstanceOf(ApiException::class.java)

        verify(moneyService, never()).reserveForWithdrawal(nn(any(User::class.java)), nn(any(BigDecimal::class.java)))
    }

    @Test
    fun `create propagates insufficient-funds from the reserve`() {
        willThrow(ApiException(HttpStatus.BAD_REQUEST, "Not enough money"))
            .given(moneyService)
            .reserveForWithdrawal(nn(any(User::class.java)), nn(any(BigDecimal::class.java)))

        assertThatThrownBy { service().create(user, request("100")) }
            .isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `reject refunds the hold and records the reason`() {
        given(cryptoWithdrawalRepository.findById(10L))
            .willReturn(Optional.of(withdrawal(10L, CryptoWithdrawalStatus.REQUESTED)))

        val result = service().reject(10L, adminId = 99L, reason = "bad address")

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.REJECTED)
        assertThat(result.rejectionReason).isEqualTo("bad address")
        assertThat(result.approvedBy).isEqualTo(99L)

        val refunded = ArgumentCaptor.forClass(BigDecimal::class.java)
        verify(moneyService).releaseWithdrawal(nn(any(User::class.java)), nn(refunded.capture()))
        assertThat(refunded.value).isEqualByComparingTo("101")
    }

    @Test
    fun `approve only acts on a requested withdrawal`() {
        given(cryptoWithdrawalRepository.findById(11L))
            .willReturn(Optional.of(withdrawal(11L, CryptoWithdrawalStatus.APPROVED)))

        assertThatThrownBy { service().approve(11L, adminId = 99L) }
            .isInstanceOf(ApiException::class.java)
    }
}
