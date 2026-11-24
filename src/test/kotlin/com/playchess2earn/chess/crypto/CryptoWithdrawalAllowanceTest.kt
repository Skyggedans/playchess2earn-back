package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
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
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.http.HttpStatus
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
    private val confirmationService = mock(CryptoWithdrawalConfirmationService::class.java)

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
        autoApprove: String = "0",
        isConfirming: Boolean = false,
    ): CryptoWithdrawalService {
        val properties =
            CryptoProperties(
                networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
                withdrawal =
                    CryptoProperties.Withdrawal(
                        dailyLimitUsd = BigDecimal(dailyLimit),
                        feeUsd = BigDecimal("1.00"),
                        minAmountUsd = BigDecimal("5.00"),
                        autoApproveThresholdUsd = BigDecimal(autoApprove),
                        confirmation = CryptoProperties.Confirmation(enabled = isConfirming),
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
            confirmationService,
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
        given(cryptoWithdrawalRepository.saveAndFlush(nn(any(CryptoWithdrawal::class.java))))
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
        assertThat(quote.rejectionCode).isEqualTo(ApiErrorCode.KYC_REQUIRED.name)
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
        // They gave the money back, so nothing left without verification.
        val asked = mutableListOf<Collection<CryptoWithdrawalStatus>>()

        given(cryptoWithdrawalRepository.sumAmountUsd(anyLong(), nn(any()))).willAnswer {
            asked += it.getArgument<Collection<CryptoWithdrawalStatus>>(1)

            BigDecimal.ZERO
        }

        service().lifetimeWithdrawnUsd(user)

        assertThat(asked).isNotEmpty
        assertThat(asked.single())
            .doesNotContain(CryptoWithdrawalStatus.REJECTED, CryptoWithdrawalStatus.FAILED, CryptoWithdrawalStatus.CANCELLED)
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
    fun `an account already past the allowance has nothing left rather than a negative`() {
        withdrawnEver("900")

        assertThat(service().quote(user, CryptoNetwork.ETH, null).unverifiedRemainingUsd)
            .isEqualByComparingTo("0.00")
    }

    // ------------------------------------------ identity first (EG-843)

    /** Every row the service wrote, whichever way it wrote it. */
    private fun written(): List<CryptoWithdrawal> =
        mockingDetails(cryptoWithdrawalRepository)
            .invocations
            .filter { it.method.name == "save" || it.method.name == "saveAndFlush" }
            .map { it.getArgument<CryptoWithdrawal>(0) }

    /** Nothing was filed, no code was spent and no money moved. */
    private fun assertNothingMoved() {
        verify(moneyService, never()).reserveForWithdrawal(nn(any(User::class.java)), nn(any(BigDecimal::class.java)))
        verifyNoInteractions(confirmationService)
        assertThat(written()).isEmpty()
    }

    private fun standing(status: KycStatus) {
        given(kycStandingPort.standingFor(anyLong())).willReturn(KycStanding(status))
    }

    /** The shipped defaults: identity required before the first withdrawal. */
    private fun shipped(): CryptoWithdrawalService =
        CryptoWithdrawalService(
            CryptoProperties(
                networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
                withdrawal =
                    CryptoProperties.Withdrawal(
                        dailyLimitUsd = BigDecimal("1000"),
                        feeUsd = BigDecimal("1.00"),
                        minAmountUsd = BigDecimal("5.00"),
                        confirmation = CryptoProperties.Confirmation(enabled = true),
                    ),
            ),
            cryptoWithdrawalRepository,
            moneyService,
            payoutHoldPort,
            autoWithdrawalPauseService,
            kycStandingPort,
            KycProperties(),
            confirmationService,
        )

    private fun refusedWith(code: ApiErrorCode, origin: CryptoWithdrawalOrigin = CryptoWithdrawalOrigin.USER) {
        assertThatThrownBy { shipped().create(user, request("50").copy(confirmationCode = "123456"), origin) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.code).isEqualTo(code)
                assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
            }

        assertNothingMoved()
    }

    @Test
    fun `by default nothing leaves without a verified identity, however little`() {
        assertThat(KycProperties().allowance.enforce).isTrue()
        assertThat(KycProperties().allowance.lifetimeUsd).isEqualByComparingTo("0")

        standing(KycStatus.NOT_STARTED)

        refusedWith(ApiErrorCode.KYC_REQUIRED)
    }

    @Test
    fun `a check still being drafted is refused as not started`() {
        standing(KycStatus.DRAFT)

        refusedWith(ApiErrorCode.KYC_REQUIRED)
    }

    @Test
    fun `a check in review is refused with its own code`() {
        standing(KycStatus.IN_REVIEW)

        refusedWith(ApiErrorCode.KYC_IN_REVIEW)
    }

    @Test
    fun `a rejected check is refused with its own code`() {
        standing(KycStatus.REJECTED)

        refusedWith(ApiErrorCode.KYC_REJECTED)
    }

    @Test
    fun `an account that withdrew under the old allowance verifies before its next withdrawal`() {
        withdrawnEver("300")
        standing(KycStatus.NOT_STARTED)

        refusedWith(ApiErrorCode.KYC_REQUIRED)
    }

    @Test
    fun `the identity refusal comes before the amount checks, so it is the one reported`() {
        standing(KycStatus.NOT_STARTED)

        val quote = shipped().quote(user, CryptoNetwork.ETH, BigDecimal("1"))

        assertThat(quote.valid).isFalse()
        assertThat(quote.rejectionCode).isEqualTo(ApiErrorCode.KYC_REQUIRED.name)
        assertThat(quote.verificationRequired).isTrue()
        assertThat(quote.maxAmountUsd).isEqualByComparingTo("0")
    }

    @Test
    fun `a standing instruction is refused without a verified identity`() {
        standing(KycStatus.NOT_STARTED)

        refusedWith(ApiErrorCode.KYC_REQUIRED, CryptoWithdrawalOrigin.AUTO_INSTRUCTION)
    }

    @Test
    fun `a self-exclusion payout waits for the identity check too`() {
        standing(KycStatus.NOT_STARTED)

        refusedWith(ApiErrorCode.KYC_REQUIRED, CryptoWithdrawalOrigin.SELF_EXCLUSION)
    }

    @Test
    fun `a verified account withdraws`() {
        standing(KycStatus.APPROVED)

        assertThat(shipped().create(user, request("50").copy(confirmationCode = "123456"))).isNotNull()
        verify(moneyService).reserveForWithdrawal(user, BigDecimal("50"))
    }

    @Test
    fun `requireIdentityFor refuses before a code is sent`() {
        standing(KycStatus.IN_REVIEW)

        assertThatThrownBy { shipped().requireIdentityFor(user, BigDecimal("50")) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.code).isEqualTo(ApiErrorCode.KYC_IN_REVIEW)
            }

        standing(KycStatus.APPROVED)

        shipped().requireIdentityFor(user, BigDecimal("50"))
    }
}
