package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.util.Date

/**
 * A deposit cap has to be answered before an address is handed out, and the sum
 * it is judged against has to include what the caller has already promised
 * elsewhere — three open $500 intents would otherwise each pass on their own
 * and $1,500 would land.
 */
class CryptoDepositIntentResponsibleTest {
    private val cryptoDepositIntentRepository = mock(CryptoDepositIntentRepository::class.java)
    private val cryptoAddressService = mock(CryptoAddressService::class.java)
    private val responsibleGuard = mock(ResponsibleGuard::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private val service =
        CryptoDepositIntentService(
            CryptoProperties(
                networks = CryptoProperties.Networks(
                    eth = CryptoProperties.Network(enabled = true, minDepositUsd = BigDecimal("10.00")),
                    trx = CryptoProperties.Network(enabled = false),
                ),
            ),
            cryptoDepositIntentRepository,
            mock(CryptoDepositRepository::class.java),
            cryptoAddressService,
            mock(MoneyService::class.java),
            responsibleGuard,
        )

    private fun promised(amount: String) {
        given(
            cryptoDepositIntentRepository.sumOpenExpectedUsdExcluding(
                anyLong(),
                nn(any()),
                nn(any(Date::class.java)),
                nn(any()),
                nn(any()),
            ),
        ).willReturn(BigDecimal(amount))
    }

    @Test
    fun `an intent over the daily cap is refused before an address is issued`() {
        promised("0")
        willThrow(CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.RG_DEPOSIT_LIMIT, "nope"))
            .given(responsibleGuard)
            .requireDepositAllowed(nn(anyLong()), nn(any()), nn(any()))

        val thrown = assertThrows(CodedApiException::class.java) {
            service.create(user, CryptoNetwork.ETH, CryptoToken.USDT, BigDecimal("150"))
        }

        assertThat(thrown.code).isEqualTo(ApiErrorCode.RG_DEPOSIT_LIMIT)
        // No address derived, no row written: a refused promise leaves no trace.
        verifyNoInteractions(cryptoAddressService)
    }

    @Test
    fun `what is already promised elsewhere is handed to the guard`() {
        promised("300")
        willThrow(CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.RG_DEPOSIT_LIMIT, "nope"))
            .given(responsibleGuard)
            .requireDepositAllowed(nn(anyLong()), nn(any()), nn(any()))

        assertThrows(CodedApiException::class.java) {
            service.create(user, CryptoNetwork.ETH, CryptoToken.USDT, BigDecimal("150"))
        }

        verify(responsibleGuard).requireDepositAllowed(1L, BigDecimal("150"), BigDecimal("300"))
    }

    @Test
    fun `the minimum is still answered first, so a tiny promise never reaches the cap`() {
        assertThrows(Exception::class.java) {
            service.create(user, CryptoNetwork.ETH, CryptoToken.USDT, BigDecimal("1"))
        }

        verifyNoInteractions(responsibleGuard)
    }
}
