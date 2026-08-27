package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStanding
import com.playchess2earn.chess.shared.kyc.KycStandingPort
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.util.Date

/**
 * The no-verification allowance: a lifetime cap, distinct from the daily one,
 * that a verified account does not have.
 */
class CryptoWithdrawalAllowanceTest {
    private val cryptoWithdrawalRepository = mock(CryptoWithdrawalRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val payoutHoldPort = mock(PayoutHoldPort::class.java)
    private val autoWithdrawalPauseService = mock(AutoWithdrawalPauseService::class.java)
    private val kycStandingPort = mock(KycStandingPort::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun request(amount: String) =
        CryptoWithdrawalRequestDto(
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            toAddress = "0xdest",
            amount = BigDecimal(amount),
        )

    private fun service(
        isEnforced: Boolean = true,
        lifetimeUsd: String = "500.00",
        dailyLimit: String = "1000",
    ): CryptoWithdrawalService {
        val properties =
            CryptoProperties(
                networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
                withdrawal =
                    CryptoProperties.Withdrawal(
                        dailyLimitUsd = BigDecimal(dailyLimit),
                        feeUsd = BigDecimal("1.00"),
                        minAmountUsd = BigDecimal("5.00"),
                    ),
            )

        return CryptoWithdrawalService(
            properties,
            cryptoWithdrawalRepository,
            moneyService,
            payoutHoldPort,
            autoWithdrawalPauseService,
            kycStandingPort,
            KycProperties(
                allowance = KycProperties.Allowance(enforce = isEnforced, lifetimeUsd = BigDecimal(lifetimeUsd)),
            ),
            mock(CryptoWithdrawalConfirmationService::class.java),
        )
    }

    /** How much this account has ever taken out. */
    private fun withdrawnEver(amount: String) {
        given(cryptoWithdrawalRepository.sumAmountUsd(anyLong(), nn(any()))).willReturn(BigDecimal(amount))
    }

    private fun verified(isVerified: Boolean) {
        given(kycStandingPort.standingFor(anyLong()))
            .willReturn(KycStanding(if (isVerified) KycStatus.APPROVED else KycStatus.NOT_STARTED))
    }

    @BeforeEach
    fun setUp() {
        given(cryptoWithdrawalRepository.save(nn(any(CryptoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoWithdrawal>(0) }
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal.ZERO)
        given(moneyService.findBalance(nn(any(User::class.java))))
            .willReturn(UserBalance(user = user, availableAmount = BigDecimal("5000")))

        withdrawnEver("0")
        verified(false)
    }

    @Test
    fun `an unverified account may withdraw up to the allowance`() {
        withdrawnEver("420")

        assertThat(service().quote(user, CryptoNetwork.ETH, BigDecimal("80")).valid).isTrue()
    }

    @Test
    fun `the withdrawal that would cross the allowance is refused by a code, not a sentence`() {
        // The one refusal whose remedy is a different screen. A client that had
        // to match on English to find it would break on a reword.
        withdrawnEver("420")

        val quote = service().quote(user, CryptoNetwork.ETH, BigDecimal("100"))

        assertThat(quote.valid).isFalse()
        assertThat(quote.rejectionCode).isEqualTo(ApiErrorCode.KYC_ALLOWANCE_EXCEEDED.name)
        assertThat(quote.verificationRequired).isTrue()

        assertThatThrownBy { service().create(user, request("100")) }
            .isInstanceOf(CodedApiException::class.java)
    }

    @Test
    fun `the remainder is still withdrawable`() {
        // The mockup's "withdraw $80 without it": hitting the cap must not
        // freeze what is under it.
        withdrawnEver("420")

        val quote = service().quote(user, CryptoNetwork.ETH, null)

        assertThat(quote.unverifiedRemainingUsd).isEqualByComparingTo("80.00")
        assertThat(quote.maxAmountUsd).isEqualByComparingTo("80.00")
    }

    @Test
    fun `a verified account is not capped`() {
        withdrawnEver("4000")
        verified(true)

        val quote = service().quote(user, CryptoNetwork.ETH, BigDecimal("900"))

        assertThat(quote.valid).isTrue()
        assertThat(quote.verified).isTrue()
        assertThat(quote.unverifiedRemainingUsd).isNull()
    }

    @Test
    fun `the allowance counts gross, so the fee cannot stretch it`() {
        // Two caps computed on different bases is a bug nobody notices.
        withdrawnEver("495")

        assertThat(service().quote(user, CryptoNetwork.ETH, BigDecimal("6")).valid).isFalse()
    }

    @Test
    fun `refused and failed withdrawals never count against it`() {
        // They gave the money back, so nothing left without verification. The
        // sum reads the same statuses the daily limit does, rather than a
        // second list that can drift from it.
        val asked = mutableListOf<Collection<CryptoWithdrawalStatus>>()

        given(cryptoWithdrawalRepository.sumAmountUsd(anyLong(), nn(any()))).willAnswer {
            asked += it.getArgument<Collection<CryptoWithdrawalStatus>>(1)

            BigDecimal.ZERO
        }

        service().lifetimeWithdrawnUsd(user)

        assertThat(asked).isNotEmpty
        assertThat(asked.single())
            .doesNotContain(CryptoWithdrawalStatus.REJECTED, CryptoWithdrawalStatus.FAILED)
            .contains(CryptoWithdrawalStatus.COMPLETED, CryptoWithdrawalStatus.REQUESTED)
    }

    @Test
    fun `the daily limit still applies to a verified account`() {
        verified(true)
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal("950"))

        val quote = service(dailyLimit = "1000").quote(user, CryptoNetwork.ETH, BigDecimal("100"))

        assertThat(quote.valid).isFalse()
        assertThat(quote.rejectionReason).isEqualTo("Daily withdrawal limit exceeded")
    }

    @Test
    fun `nothing is capped, and nothing is reported, while enforcement is off`() {
        // The absence of the figures IS the "switched off" signal — no separate
        // feature flag travels with them.
        withdrawnEver("4000")

        val quote = service(isEnforced = false).quote(user, CryptoNetwork.ETH, BigDecimal("900"))

        assertThat(quote.valid).isTrue()
        assertThat(quote.verificationRequired).isFalse()
        assertThat(quote.unverifiedAllowanceUsd).isNull()
        assertThat(quote.unverifiedUsedUsd).isNull()
        assertThat(quote.unverifiedRemainingUsd).isNull()
    }

    @Test
    fun `a self-exclusion payout is not held behind the allowance`() {
        // Returning somebody's balance when they close their account is a
        // promise, not a request. Capping it would pay an unverified player
        // $500 of their $2,000 and trap the rest.
        withdrawnEver("1900")

        assertThat(
            service().create(user, request("900"), CryptoWithdrawalOrigin.SELF_EXCLUSION),
        ).isNotNull()

        assertThatThrownBy { service().create(user, request("900"), CryptoWithdrawalOrigin.USER) }
            .isInstanceOf(CodedApiException::class.java)
    }

    @Test
    fun `an account already past the allowance has nothing left rather than a negative`() {
        withdrawnEver("900")

        assertThat(service().quote(user, CryptoNetwork.ETH, null).unverifiedRemainingUsd)
            .isEqualByComparingTo("0.00")
    }
}
