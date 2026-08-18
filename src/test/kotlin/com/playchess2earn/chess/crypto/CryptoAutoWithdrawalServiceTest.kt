package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal

class CryptoAutoWithdrawalServiceTest {
    private val autoWithdrawalRepository = mock(CryptoAutoWithdrawalRepository::class.java)
    private val withdrawalRepository = mock(CryptoWithdrawalRepository::class.java)
    private val withdrawalService = mock(CryptoWithdrawalService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    // Networks default to disabled and every Withdrawal field has a default, so
    // a bare CryptoProperties() would refuse every save with "Network ETH is
    // not enabled". Turn ETH on for the fixture.
    private val cryptoProperties =
        CryptoProperties(
            networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
        )

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    // Mockito's any() returns null, and Kotlin inserts a call-site null-check
    // because minAmountUsd's parameter is non-nullable — the codebase's
    // established workaround for that (see e.g. UserServiceTest.nn).
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        // minAmountUsd lives on the real withdrawal service so the floor cannot
        // drift between the form and the scheduler. Here it is a mock, and an
        // unstubbed BigDecimal comes back null — which would NPE the comparison
        // rather than fail an assertion.
        given(withdrawalService.minAmountUsd(nn(any()))).willReturn(BigDecimal("5"))
    }

    private val service =
        CryptoAutoWithdrawalService(
            cryptoProperties = cryptoProperties,
            cryptoAutoWithdrawalRepository = autoWithdrawalRepository,
            cryptoWithdrawalRepository = withdrawalRepository,
            cryptoWithdrawalService = withdrawalService,
            moneyService = moneyService,
            eventPublisher = eventPublisher,
        )

    private fun completed(
        address: String,
        token: CryptoToken = CryptoToken.USDT,
    ) = CryptoWithdrawal(
        id = 1L,
        user = user,
        network = CryptoNetwork.ETH,
        token = token,
        toAddress = address,
        amount = BigDecimal("100"),
        amountUsd = BigDecimal("100"),
        feeUsd = BigDecimal("1"),
        totalChargeUsd = BigDecimal("100"),
        netAmount = BigDecimal("99"),
        status = CryptoWithdrawalStatus.COMPLETED,
    )

    @Test
    fun `the whitelist is the distinct set of completed destinations`() {
        given(withdrawalRepository.findAllByUserIdAndStatus(1L, CryptoWithdrawalStatus.COMPLETED))
            .willReturn(listOf(completed("0xa"), completed("0xa"), completed("0xb", CryptoToken.USDC)))

        assertThat(service.payoutAddresses(user)).containsExactlyInAnyOrder(
            CryptoPayoutAddress(CryptoNetwork.ETH, CryptoToken.USDT, "0xa"),
            CryptoPayoutAddress(CryptoNetwork.ETH, CryptoToken.USDC, "0xb"),
        )
    }

    @Test
    fun `a user who has never withdrawn has no destination to offer`() {
        given(withdrawalRepository.findAllByUserIdAndStatus(1L, CryptoWithdrawalStatus.COMPLETED))
            .willReturn(emptyList())

        assertThat(service.payoutAddresses(user)).isEmpty()
    }

    private fun save(
        threshold: String = "50",
        address: String = "0xa",
        enabled: Boolean = true,
    ) = service.save(
        user = user,
        enabled = enabled,
        thresholdUsd = BigDecimal(threshold),
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        toAddress = address,
    )

    private fun whitelist(vararg addresses: String) {
        given(withdrawalRepository.findAllByUserIdAndStatus(1L, CryptoWithdrawalStatus.COMPLETED))
            .willReturn(addresses.map { completed(it) })
    }

    @Test
    fun `an address the user has never been paid out to is refused`() {
        whitelist("0xa")

        assertThatThrownBy { save(address = "0xattacker") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("already been paid out")

        verify(autoWithdrawalRepository, never()).save(nn(any()))
    }

    @Test
    fun `a threshold under the withdrawal minimum is refused`() {
        whitelist("0xa")

        assertThatThrownBy { save(threshold = "1") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Minimum threshold")
    }

    @Test
    fun `turning it off needs no destination check`() {
        whitelist()

        given(autoWithdrawalRepository.findByUserId(1L)).willReturn(null)
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        assertThat(save(enabled = false).enabled).isFalse()
    }

    @Test
    fun `a valid instruction is stored`() {
        whitelist("0xa")

        given(autoWithdrawalRepository.findByUserId(1L)).willReturn(null)
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        val saved = save()

        assertThat(saved.enabled).isTrue()
        assertThat(saved.thresholdUsd).isEqualByComparingTo(BigDecimal("50"))
        assertThat(saved.toAddress).isEqualTo("0xa")
    }
}
