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
import org.hibernate.exception.ConstraintViolationException
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.sql.SQLException
import java.time.Duration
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

    // ------------------------------------------ waiting for the identity check

    /** The same request, filed to wait for the identity check rather than be refused for the lack of one. */
    private fun deferred(amount: String) = request(amount).copy(awaitVerification = true)

    /** Every row the service wrote, whichever way it wrote it. */
    private fun written(): List<CryptoWithdrawal> =
        mockingDetails(cryptoWithdrawalRepository)
            .invocations
            .filter { it.method.name == "save" || it.method.name == "saveAndFlush" }
            .map { it.getArgument<CryptoWithdrawal>(0) }

    /** Nothing was filed and no money moved. */
    private fun assertNothingFiled() {
        verify(moneyService, never()).reserveForWithdrawal(nn(any(User::class.java)), nn(any(BigDecimal::class.java)))
        assertThat(written()).isEmpty()
    }

    /** A request of [user] already waiting for the check. */
    private fun alreadyWaiting() =
        CryptoWithdrawal(
            id = 3L,
            user = user,
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            toAddress = "0xdest",
            amount = BigDecimal("200"),
            amountUsd = BigDecimal("200"),
            feeUsd = BigDecimal("1"),
            totalChargeUsd = BigDecimal("200"),
            netAmount = BigDecimal("199"),
            status = CryptoWithdrawalStatus.AWAITING_KYC,
        )

    @Test
    fun `past the allowance with awaitVerification the money is reserved and the request waits`() {
        // $420 out already and $100 asked: $20 past the $500. Under the
        // auto-approve threshold too, so only the wait keeps it from going out.
        withdrawnEver("420")
        given(payoutHoldPort.hold(anyLong())).willReturn(PayoutHold("A fair-play review", null))

        val result = service(autoApprove = "1000").create(user, deferred("100"))

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.AWAITING_KYC)
        assertThat(written()).singleElement().satisfies({ assertThat(it.status).isEqualTo(CryptoWithdrawalStatus.AWAITING_KYC) })
        verify(moneyService).reserveForWithdrawal(user, BigDecimal("100"))

        // Nothing is decided while it waits: no hold looked at, no approval, no
        // place in the queue. The release decides all of that once the check passes.
        verifyNoInteractions(payoutHoldPort)
        assertThat(result.holdReason).isNull()
        assertThat(result.autoApproveAfter).isNull()
        assertThat(result.approvedAt).isNull()
        assertThat(result.queuedAt).isNull()
        assertThat(result.reviewStartedAt).isNull()
        assertThat(result.kycReleasedAt).isNull()
        assertThat(result.filedByAutoWithdrawal).isFalse()
        assertThat(result.isCancellable).`as`("the owner may still call it back").isTrue()
    }

    @Test
    fun `a waiting request is confirmed by its code like any request a person files`() {
        withdrawnEver("420")

        service(isConfirming = true).create(user, deferred("100").copy(confirmationCode = "123456"))

        verify(confirmationService).verifyAndConsume(nn(any()), nn(any()), nn(eq("123456")))
    }

    @Test
    fun `without awaitVerification the allowance still refuses as before`() {
        withdrawnEver("420")

        assertThatThrownBy { service().create(user, request("100")) }
            .isInstanceOf(CodedApiException::class.java)
            .hasFieldOrPropertyWithValue("code", ApiErrorCode.KYC_ALLOWANCE_EXCEEDED)
            .hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST)

        assertNothingFiled()
    }

    /** One filed withdrawal as the sums see it: its status, its gross amount and the day it was filed. */
    private data class Filed(
        val status: CryptoWithdrawalStatus,
        val amountUsd: BigDecimal,
        val createdAt: Date,
    )

    @Test
    fun `a waiting request counts toward today's limit but not toward the lifetime allowance`() {
        // $420 paid out last week; $200 filed today, waiting for the check.
        val filed =
            listOf(
                Filed(CryptoWithdrawalStatus.COMPLETED, BigDecimal("420"), Date(System.currentTimeMillis() - Duration.ofDays(7).toMillis())),
                Filed(CryptoWithdrawalStatus.AWAITING_KYC, BigDecimal("200"), Date()),
            )

        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java)))).willAnswer { call ->
            val statuses = call.getArgument<Collection<CryptoWithdrawalStatus>>(1)
            val since = call.getArgument<Date>(2)

            filed.filter { it.status in statuses && !it.createdAt.before(since) }.fold(BigDecimal.ZERO) { sum, it -> sum.add(it.amountUsd) }
        }
        given(cryptoWithdrawalRepository.sumAmountUsd(anyLong(), nn(any()))).willAnswer { call ->
            val statuses = call.getArgument<Collection<CryptoWithdrawalStatus>>(1)

            filed.filter { it.status in statuses }.fold(BigDecimal.ZERO) { sum, it -> sum.add(it.amountUsd) }
        }

        val svc = service()
        val quote = svc.quote(user, CryptoNetwork.ETH, null)

        // The $200 was filed today, so today has $800 left.
        assertThat(quote.dailyRemainingUsd).isEqualByComparingTo("800")
        // It has not left without verification, so the allowance has not spent it.
        assertThat(quote.unverifiedUsedUsd).isEqualByComparingTo("420")
        assertThat(quote.unverifiedRemainingUsd).isEqualByComparingTo("80.00")
        // The $80 still allowed without the check stays withdrawable on its own.
        assertThat(svc.quote(user, CryptoNetwork.ETH, BigDecimal("80")).valid).isTrue()
        assertThat(svc.quote(user, CryptoNetwork.ETH, BigDecimal("81")).rejectionCode).isEqualTo(ApiErrorCode.KYC_ALLOWANCE_EXCEEDED.name)
    }

    @Test
    fun `a second waiting request is refused with WITHDRAWAL_AWAITING_KYC`() {
        withdrawnEver("420")
        given(cryptoWithdrawalRepository.findAllByUserIdAndStatus(1L, CryptoWithdrawalStatus.AWAITING_KYC))
            .willReturn(listOf(alreadyWaiting()))

        assertThatThrownBy { service(isConfirming = true).create(user, deferred("100").copy(confirmationCode = "123456")) }
            .isInstanceOf(CodedApiException::class.java)
            .hasFieldOrPropertyWithValue("code", ApiErrorCode.WITHDRAWAL_AWAITING_KYC)
            .hasFieldOrPropertyWithValue("status", HttpStatus.CONFLICT)

        // Refused before the code is spent and before the money moves.
        verify(confirmationService, never()).verifyAndConsume(nn(any()), nn(any()), any())
        assertNothingFiled()
    }

    @Test
    fun `two waiting requests filed at once get the same answer from the unique index`() {
        // Both read "none waiting" before either committed. The partial unique
        // index refuses the second insert, and the answer is the same 409.
        withdrawnEver("420")
        given(cryptoWithdrawalRepository.saveAndFlush(nn(any(CryptoWithdrawal::class.java)))).willThrow(
            DataIntegrityViolationException(
                "could not execute statement",
                ConstraintViolationException(
                    "duplicate key value violates unique constraint",
                    SQLException("duplicate key value violates unique constraint \"uq_crypto_withdrawals_awaiting_kyc\""),
                    "uq_crypto_withdrawals_awaiting_kyc",
                ),
            ),
        )

        assertThatThrownBy { service().create(user, deferred("100")) }
            .isInstanceOf(CodedApiException::class.java)
            .hasFieldOrPropertyWithValue("code", ApiErrorCode.WITHDRAWAL_AWAITING_KYC)
            .hasFieldOrPropertyWithValue("status", HttpStatus.CONFLICT)
    }

    @Test
    fun `a refusal other than the allowance is not turned into a wait`() {
        // Past the allowance and over today's limit too: the limit answers, and
        // no identity check lifts a daily limit. Nor a minimum, nor a network.
        withdrawnEver("420")

        assertThatThrownBy { service(dailyLimit = "50").create(user, deferred("100")) }
            .isInstanceOf(ApiException::class.java)
            .isNotInstanceOf(CodedApiException::class.java)
            .hasMessageContaining("Daily withdrawal limit exceeded")
        assertThatThrownBy { service().create(user, deferred("2")) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Minimum withdrawal")
        assertThatThrownBy { service().create(user, deferred("100").copy(network = CryptoNetwork.TRX)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Network TRX is not enabled")

        assertNothingFiled()
    }

    @Test
    fun `a machine-filed request never waits`() {
        // Nobody is there to pass the check it would wait for.
        withdrawnEver("420")

        assertThatThrownBy { service().create(user, deferred("100"), CryptoWithdrawalOrigin.AUTO_INSTRUCTION) }
            .isInstanceOf(CodedApiException::class.java)
            .hasFieldOrPropertyWithValue("code", ApiErrorCode.KYC_ALLOWANCE_EXCEEDED)

        assertNothingFiled()
    }
}
