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
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.util.Date
import java.util.Optional

class CryptoWithdrawalServiceTest {
    private val cryptoWithdrawalRepository = mock(CryptoWithdrawalRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val payoutHoldPort = mock(PayoutHoldPort::class.java)
    private val autoWithdrawalPauseService = mock(AutoWithdrawalPauseService::class.java)
    private val kycStandingPort = mock(KycStandingPort::class.java)
    private val confirmationService = mock(CryptoWithdrawalConfirmationService::class.java)

    /** Off by default, as it ships: these tests are about every OTHER rule. */
    private var kycProperties = KycProperties()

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
        filedByAutoWithdrawal: Boolean = false,
        owner: User = user,
        totalChargeUsd: String = "100",
        feeMode: CryptoWithdrawalFeeMode = CryptoWithdrawalFeeMode.DEDUCTED,
    ) = CryptoWithdrawal(
        id = id,
        user = owner,
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        toAddress = "0xdest",
        amount = BigDecimal("100"),
        amountUsd = BigDecimal("100"),
        feeUsd = BigDecimal("1"),
        totalChargeUsd = BigDecimal(totalChargeUsd),
        netAmount = BigDecimal("99"),
        feeMode = feeMode,
        status = status,
        filedByAutoWithdrawal = filedByAutoWithdrawal,
    )

    /** The same service with the confirmation code switched on. */
    private fun confirmingService(): CryptoWithdrawalService {
        val properties =
            CryptoProperties(
                networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
                withdrawal =
                    CryptoProperties.Withdrawal(
                        dailyLimitUsd = BigDecimal("1000"),
                        feeUsd = BigDecimal("1.00"),
                        minAmountUsd = BigDecimal("5.00"),
                        confirmation = CryptoProperties.Confirmation(enabled = true),
                    ),
            )

        return CryptoWithdrawalService(
            properties,
            cryptoWithdrawalRepository,
            moneyService,
            payoutHoldPort,
            autoWithdrawalPauseService,
            kycStandingPort,
            kycProperties,
            confirmationService,
        )
    }

    @BeforeEach
    fun stubKycStanding() {
        // The port answers non-null by contract; a mock that returns null is
        // describing a state the real adapter cannot produce. Here rather than
        // in the builders, because there are two of them.
        given(kycStandingPort.standingFor(anyLong())).willReturn(KycStanding(KycStatus.NOT_STARTED))
        given(cryptoWithdrawalRepository.sumAmountUsd(anyLong(), nn(any()))).willReturn(BigDecimal.ZERO)
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal.ZERO)
        given(cryptoWithdrawalRepository.save(nn(any(CryptoWithdrawal::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoWithdrawal>(0) }
    }

    private fun service(
        autoApprove: String = "0",
        dailyLimit: String = "1000",
        minAmount: String = "5.00",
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
                        minAmountUsd = BigDecimal(minAmount),
                    ),
            )
        return CryptoWithdrawalService(
            properties,
            cryptoWithdrawalRepository,
            moneyService,
            payoutHoldPort,
            autoWithdrawalPauseService,
            kycStandingPort,
            kycProperties,
            confirmationService,
        )
    }

    /** Puts a fair-play review in the way of this user's payouts. */
    private fun underReview(reason: String = "A fair-play review of this account is in progress") {
        given(payoutHoldPort.hold(1L)).willReturn(PayoutHold(reason, null))
    }

    @Test
    fun `the refusals that predate codes still carry none`() {
        // A code is a promise that a client branches on it. Handing one to
        // every refusal at once would make that promise on behalf of screens
        // that only ever printed the sentence.
        val svc = service(dailyLimit = "100")

        assertThat(svc.quote(user, CryptoNetwork.ETH, BigDecimal("2")).rejectionCode).isNull()
        assertThat(svc.quote(user, CryptoNetwork.ETH, BigDecimal("2")).rejectionReason)
            .isEqualTo("Minimum withdrawal is 5.00")
        assertThat(svc.quote(user, CryptoNetwork.ETH, BigDecimal("500")).rejectionCode).isNull()
        assertThat(svc.quote(user, CryptoNetwork.ETH, BigDecimal("500")).rejectionReason)
            .isEqualTo("Daily withdrawal limit exceeded")
    }

    @Test
    fun `a refusal the quote reports is a refusal the submission throws`() {
        val svc = service(dailyLimit = "100")

        assertThat(svc.quote(user, CryptoNetwork.ETH, BigDecimal("500")).valid).isFalse()
        assertThatThrownBy { svc.create(user, request("500")) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Daily withdrawal limit exceeded")
    }

    @Test
    fun `a withdrawal is not confirmed at all while the feature is off`() {
        // The contract every client in the field depends on: the deploy that
        // lands the endpoint must not start refusing them.
        service().create(user, request("50"))

        verify(confirmationService, never())
            .verifyAndConsume(nn(any()), nn(any()), org.mockito.ArgumentMatchers.any())
    }

    @Test
    fun `a person's withdrawal is confirmed once the feature is on`() {
        confirmingService().create(user, request("50").copy(confirmationCode = "123456"))

        verify(confirmationService).verifyAndConsume(nn(any()), nn(any()), nn(eq("123456")))
    }

    @Test
    fun `a machine-filed withdrawal never waits for a code`() {
        // Nobody is at the keyboard to read an inbox. Without this the standing
        // instruction and the self-exclusion payout both stop dead.
        confirmingService().create(user, request("50"), CryptoWithdrawalOrigin.AUTO_INSTRUCTION)
        confirmingService().create(user, request("50"), CryptoWithdrawalOrigin.SELF_EXCLUSION)

        verify(confirmationService, never())
            .verifyAndConsume(nn(any()), nn(any()), org.mockito.ArgumentMatchers.any())
    }

    @Test
    fun `a refusal the quote already reports does not cost a code`() {
        // The check runs after the cheap refusals, so being under the minimum
        // never spends the six digits somebody just read out of an e-mail.
        assertThatThrownBy { confirmingService().create(user, request("2")) }
            .isInstanceOf(ApiException::class.java)

        verify(confirmationService, never())
            .verifyAndConsume(nn(any()), nn(any()), org.mockito.ArgumentMatchers.any())
    }

    @Test
    fun `a wrong code stops the money before it moves`() {
        willThrow(
            CodedApiException(
                HttpStatus.BAD_REQUEST,
                ApiErrorCode.WITHDRAWAL_CODE_INVALID,
                "That code is not right",
            ),
        ).given(confirmationService).verifyAndConsume(nn(any()), nn(any()), org.mockito.ArgumentMatchers.any())

        assertThatThrownBy { confirmingService().create(user, request("50").copy(confirmationCode = "000000")) }
            .isInstanceOf(CodedApiException::class.java)

        verify(moneyService, never()).reserveForWithdrawal(nn(any()), nn(any()))
    }

    @Test
    fun `only a machine-filed request is stamped as one`() {
        // The stamp decides whether a later rejection pauses a standing
        // instruction. A manual withdrawal that carried it would switch off an
        // auto-withdrawal its owner never used.
        val captor = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)

        service().create(user, request("50"), CryptoWithdrawalOrigin.USER)
        service().create(user, request("50"), CryptoWithdrawalOrigin.AUTO_INSTRUCTION)
        service().create(user, request("50"), CryptoWithdrawalOrigin.SELF_EXCLUSION)

        verify(cryptoWithdrawalRepository, org.mockito.Mockito.times(3)).save(nn(captor.capture()))

        assertThat(captor.allValues.map { it.filedByAutoWithdrawal })
            .containsExactly(false, true, true)
    }

    @Test
    fun `a withdrawal defaults to having been filed by a person`() {
        // The wallet controller is the only caller that omits the origin, and
        // it is the only one with somebody at the keyboard.
        val captor = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)

        service().create(user, request("50"))

        verify(cryptoWithdrawalRepository).save(nn(captor.capture()))

        assertThat(captor.value.filedByAutoWithdrawal).isFalse()
    }

    @Test
    fun `a payout under fair-play review does not approve itself`() {
        // The detector wakes on a schedule; without this, winnings can be cashed
        // out in the hours between a suspicious game and a case being opened.
        underReview()

        val result = service(autoApprove = "1000").create(user, request("100"))

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertThat(result.holdReason).isNotNull()
    }

    @Test
    fun `the hold withholds approval without touching the money`() {
        underReview()

        service(autoApprove = "1000").create(user, request("100"))

        // Reserved exactly as always: this is not a rejection or a freeze.
        val held = ArgumentCaptor.forClass(BigDecimal::class.java)

        verify(moneyService).reserveForWithdrawal(nn(any(User::class.java)), nn(held.capture()))
        assertThat(held.value).isEqualByComparingTo("100.00")
        verify(moneyService, never()).releaseWithdrawal(nn(any(User::class.java)), nn(any(BigDecimal::class.java)))
    }

    @Test
    fun `with nothing in the way a small payout still auto-approves`() {
        given(payoutHoldPort.hold(1L)).willReturn(null)

        val result = service(autoApprove = "1000").create(user, request("100"))

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.APPROVED)
        assertThat(result.holdReason).isNull()
    }

    @Test
    fun `approving a queued request re-checks the hold`() {
        // A request can sit for days, and a review may have opened after it was
        // filed; approving on a stale row is how the money leaves during one.
        given(cryptoWithdrawalRepository.findByIdForUpdate(7L))
            .willReturn(withdrawal(7L, CryptoWithdrawalStatus.REQUESTED))
        underReview()

        assertThatThrownBy { service().approve(7L, adminId = 9L) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.CONFLICT)
    }

    @Test
    fun `once the review clears, the same request approves normally`() {
        given(cryptoWithdrawalRepository.findByIdForUpdate(7L))
            .willReturn(withdrawal(7L, CryptoWithdrawalStatus.REQUESTED))
        given(payoutHoldPort.hold(1L)).willReturn(null)

        val result = service().approve(7L, adminId = 9L)

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.APPROVED)
        assertThat(result.holdReason).isNull()
    }

    @Test
    fun `create reserves the whole amount and takes the fee out of what is sent`() {
        val result = service(autoApprove = "0").create(user, request("100"))

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        // The balance loses exactly what was asked for...
        assertThat(result.totalChargeUsd).isEqualByComparingTo("100.00")
        // ...and the chain carries the remainder.
        assertThat(result.netAmount).isEqualByComparingTo("99.00")
        assertThat(result.feeMode).isEqualTo(CryptoWithdrawalFeeMode.DEDUCTED)

        val held = ArgumentCaptor.forClass(BigDecimal::class.java)
        verify(moneyService).reserveForWithdrawal(nn(any(User::class.java)), nn(held.capture()))
        assertThat(held.value).isEqualByComparingTo("100.00")
    }

    @Test
    fun `the daily limit counts what the user asked for, not what they receive`() {
        // Otherwise the cap could be stretched by the size of the fee.
        val service = service(dailyLimit = "1000")
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal("950"))

        assertThatThrownBy { service.create(user, request("51")) }
            .isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `an amount at or below the fee is refused`() {
        assertThatThrownBy { service(minAmount = "0.50").create(user, request("1.00")) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST)

        verify(moneyService, never()).reserveForWithdrawal(nn(any(User::class.java)), nn(any(BigDecimal::class.java)))
    }

    @Test
    fun `a minimum below the fee is raised until the send survives it`() {
        // A misconfiguration must be structurally incapable of producing a zero
        // or negative broadcast, rather than relying on a second check.
        val service = service(minAmount = "0.50")

        assertThat(service.minAmountUsd(CryptoProperties.Withdrawal(feeUsd = BigDecimal("1.00"), minAmountUsd = BigDecimal("0.50"))))
            .isEqualByComparingTo("1.01")

        assertThat(service.create(user, request("1.01")).netAmount).isEqualByComparingTo("0.01")
    }

    @Test
    fun `an amount below the configured minimum is refused`() {
        assertThatThrownBy { service(minAmount = "25.00").create(user, request("10")) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST)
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
        given(cryptoWithdrawalRepository.findByIdForUpdate(10L))
            .willReturn(withdrawal(10L, CryptoWithdrawalStatus.REQUESTED))

        val result = service().reject(10L, adminId = 99L, reason = "bad address")

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.REJECTED)
        assertThat(result.rejectionReason).isEqualTo("bad address")
        assertThat(result.approvedBy).isEqualTo(99L)

        // `copy` is a hand-written full rebuild: a field left out of it is
        // silently dropped by every transition. The net is what the chain
        // carries, so losing it here would pay out zero.
        assertThat(result.netAmount).isEqualByComparingTo("99")
        assertThat(result.feeMode).isEqualTo(CryptoWithdrawalFeeMode.DEDUCTED)

        val refunded = ArgumentCaptor.forClass(BigDecimal::class.java)
        verify(moneyService).releaseWithdrawal(nn(any(User::class.java)), nn(refunded.capture()))
        assertThat(refunded.value).isEqualByComparingTo("100")
    }

    @Test
    fun `an admin may reject a request waiting for KYC and its money comes back`() {
        // A request can wait for an identity check that never comes. An admin
        // can still turn it down, and its reserve goes back as a reject's does.
        given(cryptoWithdrawalRepository.findByIdForUpdate(10L))
            .willReturn(withdrawal(10L, CryptoWithdrawalStatus.AWAITING_KYC))

        val result = service().reject(10L, adminId = 99L, reason = "bad address")

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.REJECTED)
        assertThat(result.rejectionReason).isEqualTo("bad address")
        assertThat(filed().status).`as`("the row as saved").isEqualTo(CryptoWithdrawalStatus.REJECTED)

        // The row lock first, then the balance.
        val order = inOrder(cryptoWithdrawalRepository, moneyService)

        order.verify(cryptoWithdrawalRepository).findByIdForUpdate(10L)
        order.verify(moneyService).releaseWithdrawal(user, BigDecimal("100"))
    }

    @Test
    fun `an admin cannot approve a request still waiting for KYC`() {
        // Only the identity check releases it; an approve stays a 400 for
        // anything that is not waiting for a person.
        given(cryptoWithdrawalRepository.findByIdForUpdate(10L))
            .willReturn(withdrawal(10L, CryptoWithdrawalStatus.AWAITING_KYC))

        assertThatThrownBy { service().approve(10L, adminId = 99L) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST)
            .hasMessageContaining("Withdrawal is not awaiting approval")

        verify(cryptoWithdrawalRepository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `rejecting a withdrawal an instruction filed asks the pause service to stop it`() {
        // Whether the instruction actually gets switched off, and the owner
        // told, is AutoWithdrawalPauseService's own behaviour (see its test) —
        // this only pins that reject() calls it at all, and hands it the
        // *rejected* row (status REJECTED), not the pre-reject one, so a
        // check against stale state can never misfire.
        given(cryptoWithdrawalRepository.findByIdForUpdate(10L))
            .willReturn(withdrawal(10L, CryptoWithdrawalStatus.REQUESTED, filedByAutoWithdrawal = true))

        val result = service().reject(10L, adminId = 99L, reason = "bad address")

        verify(autoWithdrawalPauseService).pauseIfAutoFiled(result, failed = false)
    }

    @Test
    fun `rejecting a manually-submitted withdrawal still calls the pause service, which is where the no-op lives`() {
        // filedByAutoWithdrawal defaults to false here — a human typed this
        // request, so nothing about pausing an instruction applies to it. The
        // call still happens (AutoWithdrawalPauseServiceTest proves it is
        // where the no-op is enforced); this test only guards against reject()
        // itself growing a shortcut that skips the call for a manual row,
        // which would silently stop covering the manual case at all.
        given(cryptoWithdrawalRepository.findByIdForUpdate(11L))
            .willReturn(withdrawal(11L, CryptoWithdrawalStatus.REQUESTED))

        val result = service().reject(11L, adminId = 99L, reason = "bad address")

        assertThat(result.filedByAutoWithdrawal).isFalse()
        verify(autoWithdrawalPauseService).pauseIfAutoFiled(result, failed = false)
    }

    // ------------------------------------------------------------------ quote

    /** What the ledger reports the user can spend. */
    private fun availableBalance(amount: String) {
        given(moneyService.findBalance(nn(any(User::class.java))))
            .willReturn(UserBalance(user = user, availableAmount = BigDecimal(amount), pendingAmount = BigDecimal.ZERO))
    }

    @Test
    fun `the quote nets the fee out of the amount`() {
        availableBalance("500")

        val quote = service().quote(user, CryptoNetwork.ETH, BigDecimal("50"))

        assertThat(quote.feeUsd).isEqualByComparingTo("1.00")
        assertThat(quote.netAmountUsd).isEqualByComparingTo("49.00")
        assertThat(quote.valid).isTrue()
        assertThat(quote.rejectionReason).isNull()
    }

    @Test
    fun `the quote reports what is left of today's limit`() {
        val service = service(dailyLimit = "1000")

        availableBalance("500")
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal("400"))

        val quote = service.quote(user, CryptoNetwork.ETH, null)

        assertThat(quote.dailyRemainingUsd).isEqualByComparingTo("600")
        // The max control offers the lower of the two, never more.
        assertThat(quote.maxAmountUsd).isEqualByComparingTo("500")
    }

    @Test
    fun `a limit already spent leaves nothing to withdraw rather than a negative`() {
        val service = service(dailyLimit = "1000")

        availableBalance("500")
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal("1200"))

        val quote = service.quote(user, CryptoNetwork.ETH, null)

        assertThat(quote.dailyRemainingUsd).isEqualByComparingTo("0")
        assertThat(quote.maxAmountUsd).isEqualByComparingTo("0")
    }

    @Test
    fun `the quote with no amount is just the limits`() {
        availableBalance("500")

        val quote = service().quote(user, CryptoNetwork.ETH, null)

        assertThat(quote.amountUsd).isNull()
        assertThat(quote.netAmountUsd).isNull()
        // Nothing has been asked for yet, so there is nothing to refuse.
        assertThat(quote.valid).isTrue()
    }

    @Test
    fun `the quote reports a refusal instead of throwing it`() {
        // A form that errors while the amount is still being typed flickers.
        availableBalance("500")

        val quote = service().quote(user, CryptoNetwork.ETH, BigDecimal("1"))

        assertThat(quote.valid).isFalse()
        assertThat(quote.rejectionReason).contains("Minimum withdrawal")
    }

    @Test
    fun `every amount the quote calls invalid is one the server refuses`() {
        // The point of sharing one rule: the form can never offer something
        // that submission then turns down.
        val service = service(dailyLimit = "1000")

        availableBalance("500")
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal("900"))

        for (amount in listOf("0", "1", "4.99", "5", "50", "101")) {
            val quote = service.quote(user, CryptoNetwork.ETH, BigDecimal(amount))
            val submission = runCatching { service.create(user, request(amount)) }

            assertThat(submission.isSuccess)
                .describedAs("quote said valid=%s for %s", quote.valid, amount)
                .isEqualTo(quote.valid)
        }
    }

    @Test
    fun `the quote says so when withdrawals are switched off`() {
        availableBalance("500")

        val quote = serviceDisabled().quote(user, CryptoNetwork.ETH, BigDecimal("50"))

        assertThat(quote.withdrawalsEnabled).isFalse()
        assertThat(quote.valid).isFalse()
    }

    private fun serviceDisabled(): CryptoWithdrawalService {
        given(cryptoWithdrawalRepository.sumAmountUsdSince(anyLong(), nn(any()), nn(any(Date::class.java))))
            .willReturn(BigDecimal.ZERO)

        val properties =
            CryptoProperties(
                networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
                withdrawal = CryptoProperties.Withdrawal(enabled = false),
            )

        return CryptoWithdrawalService(
            properties,
            cryptoWithdrawalRepository,
            moneyService,
            payoutHoldPort,
            autoWithdrawalPauseService,
            kycStandingPort,
            kycProperties,
            confirmationService,
        )
    }

    @Test
    fun `approve only acts on a requested withdrawal`() {
        given(cryptoWithdrawalRepository.findByIdForUpdate(11L))
            .willReturn(withdrawal(11L, CryptoWithdrawalStatus.APPROVED))

        assertThatThrownBy { service().approve(11L, adminId = 99L) }
            .isInstanceOf(ApiException::class.java)
    }

    /**
     * What a decision decides from: the withdrawal as read under its row lock
     * ([CryptoWithdrawalRowLock.findByIdForUpdate]), never a plain read
     * (EG-581). The plain read is the waiting row a decision racing another
     * would have seen; the locked read is what had been committed by the time
     * the lock was granted. The race itself, on Postgres, is
     * `CryptoWithdrawalDecisionRaceTest`.
     */
    @Test
    fun `a decision reads the withdrawal under its row lock`() {
        val waiting = withdrawal(7L, CryptoWithdrawalStatus.REQUESTED).copy(autoApproveAfter = Date(System.currentTimeMillis() - 1_000))

        given(cryptoWithdrawalRepository.findById(7L)).willReturn(Optional.of(waiting))
        given(cryptoWithdrawalRepository.findByIdForUpdate(7L)).willReturn(waiting.copy(status = CryptoWithdrawalStatus.REJECTED))
        given(payoutHoldPort.hold(1L)).willReturn(null)

        assertThatThrownBy { service().approve(7L, adminId = 9L) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Withdrawal is not awaiting approval")
        assertThatThrownBy { service().reject(7L, adminId = 9L, reason = "bad address") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Withdrawal cannot be rejected")
        assertThat(service().releaseExpiredHold(7L)).isFalse()

        verify(cryptoWithdrawalRepository, never()).save(nn(any(CryptoWithdrawal::class.java)))
        verify(moneyService, never()).releaseWithdrawal(nn(any(User::class.java)), nn(any(BigDecimal::class.java)))
    }

    @Test
    fun `a decision on a withdrawal that does not exist is a 404`() {
        // The locked read answers null for a missing row, where the plain one
        // answered an empty Optional; the decision still says not found.
        listOf<() -> Any>(
            { service().approve(404L, adminId = 9L) },
            { service().reject(404L, adminId = 9L, reason = "bad address") },
            { service().releaseExpiredHold(404L) },
        ).forEach { decision ->
            assertThatThrownBy { decision() }
                .isInstanceOf(ApiException::class.java)
                .hasFieldOrPropertyWithValue("status", HttpStatus.NOT_FOUND)
        }
    }

    // -------------------------------------------------- timed holds release

    private fun held(
        deadline: Date?,
        status: CryptoWithdrawalStatus = CryptoWithdrawalStatus.REQUESTED,
    ): CryptoWithdrawal {
        val row = withdrawal(9L, status).copy(holdReason = "held briefly", autoApproveAfter = deadline)

        given(cryptoWithdrawalRepository.findByIdForUpdate(9L)).willReturn(row)

        return row
    }

    private fun released(): CryptoWithdrawal {
        val captor = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)

        verify(cryptoWithdrawalRepository).save(nn(captor.capture()))

        return captor.value
    }

    /** What makes "withdrawals held 48 h" a term rather than a queue. */
    @Test
    fun `a delayed hold approves once its term has passed`() {
        held(deadline = Date(System.currentTimeMillis() - 1_000))
        given(payoutHoldPort.hold(1L)).willReturn(PayoutHold("held briefly", java.time.Duration.ofHours(48)))

        assertThat(service().releaseExpiredHold(9L)).isTrue()

        val saved = released()

        assertThat(saved.status).isEqualTo(CryptoWithdrawalStatus.APPROVED)
        assertThat(saved.holdReason).isNull()
        assertThat(saved.autoApproveAfter).isNull()
        // Nobody approved this. The clock did, and the audit trail should not
        // name an administrator who never looked at it.
        assertThat(saved.approvedBy).isNull()
    }

    @Test
    fun `a row still inside its term is left alone`() {
        held(deadline = Date(System.currentTimeMillis() + 60_000))

        assertThat(service().releaseExpiredHold(9L)).isFalse()

        verify(cryptoWithdrawalRepository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `a hold with no term is never released by the clock`() {
        held(deadline = null)

        assertThat(service().releaseExpiredHold(9L)).isFalse()
    }

    /**
     * A request can wait two days, and a review may open in the meantime. A clock
     * running out is permission to look again, not permission to pay.
     */
    @Test
    fun `a review that opened while the request waited blocks the release`() {
        held(deadline = Date(System.currentTimeMillis() - 1_000))
        underReview()

        assertThat(service().releaseExpiredHold(9L)).isFalse()

        val saved = released()

        assertThat(saved.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertThat(saved.holdReason).isEqualTo("A fair-play review of this account is in progress")
        // The clock is cleared: this now waits for a human, not for a deadline.
        assertThat(saved.autoApproveAfter).isNull()
    }

    @Test
    fun `an already-approved row is not released twice`() {
        held(deadline = Date(System.currentTimeMillis() - 1_000), status = CryptoWithdrawalStatus.APPROVED)

        assertThat(service().releaseExpiredHold(9L)).isFalse()
    }

    // ----------------------------------------------------- transition times

    private fun filed(): CryptoWithdrawal {
        val captor = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)

        verify(cryptoWithdrawalRepository).save(nn(captor.capture()))

        return captor.value
    }

    private fun assertNow(
        stamp: Date?,
        before: Long,
    ) {
        assertThat(stamp).isNotNull()
        assertThat(stamp!!.time).isBetween(before, System.currentTimeMillis())
    }

    @Test
    fun `an auto-approved request is stamped approved when it is filed`() {
        given(payoutHoldPort.hold(1L)).willReturn(null)
        val before = System.currentTimeMillis()

        val result = service(autoApprove = "1000").create(user, request("100"))

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.APPROVED)
        assertNow(result.approvedAt, before)
        assertThat(result.queuedAt).`as`("it never waited in the queue").isNull()
        assertThat(result.reviewStartedAt).isNull()
    }

    @Test
    fun `an admin approval stamps the approval time`() {
        given(cryptoWithdrawalRepository.findByIdForUpdate(7L)).willReturn(withdrawal(7L, CryptoWithdrawalStatus.REQUESTED))
        given(payoutHoldPort.hold(1L)).willReturn(null)
        val before = System.currentTimeMillis()

        assertNow(service().approve(7L, adminId = 9L).approvedAt, before)
    }

    @Test
    fun `a clock release stamps the approval time`() {
        held(deadline = Date(System.currentTimeMillis() - 1_000))
        given(payoutHoldPort.hold(1L)).willReturn(PayoutHold("held briefly", java.time.Duration.ofHours(48)))
        val before = System.currentTimeMillis()

        assertThat(service().releaseExpiredHold(9L)).isTrue()

        assertNow(released().approvedAt, before)
    }

    @Test
    fun `a filed request is stamped with its queue time`() {
        given(payoutHoldPort.hold(1L)).willReturn(null)
        val before = System.currentTimeMillis()

        val result = service(autoApprove = "0").create(user, request("100"))

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertNow(result.queuedAt, before)
        assertThat(result.approvedAt).isNull()
        assertThat(result.reviewStartedAt).`as`("no hold, no review").isNull()
    }

    @Test
    fun `a hold with no term starts the review clock and a timed hold does not`() {
        underReview()
        val before = System.currentTimeMillis()

        assertNow(service().create(user, request("100")).reviewStartedAt, before)

        given(payoutHoldPort.hold(1L)).willReturn(PayoutHold("Reputation band", java.time.Duration.ofHours(48)))

        val timed = service().create(user, request("100"))

        assertThat(timed.reviewStartedAt).`as`("a term is not a review").isNull()
        assertThat(timed.autoApproveAfter).isNotNull()
    }

    @Test
    fun `an approve refused by a live hold starts the review clock once`() {
        val waiting = withdrawal(7L, CryptoWithdrawalStatus.REQUESTED)

        given(cryptoWithdrawalRepository.findByIdForUpdate(7L)).willReturn(waiting)
        underReview()

        val before = System.currentTimeMillis()

        assertThatThrownBy { service().approve(7L, adminId = 9L) }.isInstanceOf(ApiException::class.java)

        val captor = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)

        verify(cryptoWithdrawalRepository).save(nn(captor.capture()))
        assertNow(captor.value.reviewStartedAt, before)

        // A second refusal leaves the moment the review began where it was.
        val started = Date(1_700_000_000_000)

        given(cryptoWithdrawalRepository.findByIdForUpdate(8L))
            .willReturn(withdrawal(8L, CryptoWithdrawalStatus.REQUESTED).copy(reviewStartedAt = started))

        assertThatThrownBy { service().approve(8L, adminId = 9L) }.isInstanceOf(ApiException::class.java)

        val again = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)

        verify(cryptoWithdrawalRepository, org.mockito.Mockito.times(2)).save(nn(again.capture()))
        assertThat(again.allValues.last().reviewStartedAt).isEqualTo(started)
    }

    @Test
    fun `a review that stops the clock release starts the review clock`() {
        held(deadline = Date(System.currentTimeMillis() - 1_000))
        underReview()
        val before = System.currentTimeMillis()

        assertThat(service().releaseExpiredHold(9L)).isFalse()

        assertNow(released().reviewStartedAt, before)
    }

    // ----------------------------------------------------------------- cancel

    /** Puts [row] behind its row lock, where a cancel reads it. */
    private fun locked(row: CryptoWithdrawal) {
        given(cryptoWithdrawalRepository.findByIdForUpdate(row.id!!)).willReturn(row)
    }

    /** The answer to a cancel that came too late: a 409 the client branches on. */
    private fun assertNotCancellable(cancel: () -> Any?) {
        assertThatThrownBy { cancel() }
            .isInstanceOf(CodedApiException::class.java)
            .hasFieldOrPropertyWithValue("code", ApiErrorCode.WITHDRAWAL_NOT_CANCELLABLE)
            .hasFieldOrPropertyWithValue("status", HttpStatus.CONFLICT)
    }

    /** A refused cancel moved no money and wrote nothing. */
    private fun assertUntouched() {
        verify(moneyService, never()).releaseWithdrawal(nn(any(User::class.java)), nn(any(BigDecimal::class.java)))
        verify(cryptoWithdrawalRepository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `a cancel returns the money at once and writes no ledger row`() {
        // Filed with the fee on top, so what the filing reserved (101) is not
        // what was asked for (100). The cancel gives back what was reserved.
        locked(withdrawal(10L, CryptoWithdrawalStatus.REQUESTED, totalChargeUsd = "101", feeMode = CryptoWithdrawalFeeMode.ADDED))
        val before = System.currentTimeMillis()

        val result = service().cancel(user, 10L)

        assertThat(result.status).isEqualTo(CryptoWithdrawalStatus.CANCELLED)
        assertNow(result.cancelledAt, before)
        assertThat(filed().status).`as`("the row as saved").isEqualTo(CryptoWithdrawalStatus.CANCELLED)

        // The row lock first, then the balance: the order every decision on a
        // withdrawal takes them in.
        val order = inOrder(cryptoWithdrawalRepository, moneyService)

        order.verify(cryptoWithdrawalRepository).findByIdForUpdate(10L)
        order.verify(moneyService).releaseWithdrawal(user, BigDecimal("101"))

        // Pending back to available and nothing else: a reserve is a hold, not a
        // settled move, so the ledger never saw it and does not see it go.
        verifyNoMoreInteractions(moneyService)
        // Only a machine's request pauses an instruction, and a machine's
        // request never gets this far.
        verifyNoInteractions(autoWithdrawalPauseService)
    }

    @Test
    fun `a request that was ever approved cannot be cancelled`() {
        // Back in REQUESTED, but approved once. Only an approved row is ever
        // signed, so this one may have a transaction out there.
        locked(withdrawal(10L, CryptoWithdrawalStatus.REQUESTED).copy(approvedAt = Date(1_700_000_000_000)))

        assertNotCancellable { service().cancel(user, 10L) }
        assertUntouched()
    }

    @Test
    fun `a request whose transaction died cannot be cancelled`() {
        // Dead past max-resends, a row goes back to REQUESTED with its tx
        // fields cleared. The raw transaction it signed may still land, so the
        // money stays reserved. Each clause on its own.
        locked(withdrawal(10L, CryptoWithdrawalStatus.REQUESTED).copy(resendCount = 1))
        locked(withdrawal(11L, CryptoWithdrawalStatus.REQUESTED).copy(txHash = "0xdead"))

        assertNotCancellable { service().cancel(user, 10L) }
        assertNotCancellable { service().cancel(user, 11L) }
        assertUntouched()
    }

    @Test
    fun `a request filed by the auto-withdrawal instruction cannot be cancelled`() {
        // Owner decision. The instruction is switched off in Settings, and a
        // self-exclusion keeps draining the balance through its instruction.
        locked(withdrawal(10L, CryptoWithdrawalStatus.REQUESTED, filedByAutoWithdrawal = true))

        assertNotCancellable { service().cancel(user, 10L) }
        assertUntouched()
        verifyNoInteractions(autoWithdrawalPauseService)
    }

    @Test
    fun `another user's withdrawal cannot be cancelled and is not revealed`() {
        val stranger = User(id = 2L, email = "s@example.com", nickname = "s", roles = listOf(UserRole.USER))

        locked(withdrawal(10L, CryptoWithdrawalStatus.REQUESTED, owner = stranger))

        // Somebody else's id answers exactly as an id that does not exist.
        listOf(10L, 404L).forEach { id ->
            assertThatThrownBy { service().cancel(user, id) }
                .isInstanceOf(ApiException::class.java)
                .isNotInstanceOf(CodedApiException::class.java)
                .hasFieldOrPropertyWithValue("status", HttpStatus.NOT_FOUND)
                .hasMessageContaining("Withdrawal $id not found")
        }

        assertUntouched()
    }

    @Test
    fun `an approved, processing or settled withdrawal cannot be cancelled`() {
        // Settled includes one already cancelled: a second tap must not give
        // the money back twice.
        listOf(
            CryptoWithdrawalStatus.APPROVED,
            CryptoWithdrawalStatus.PROCESSING,
            CryptoWithdrawalStatus.COMPLETED,
            CryptoWithdrawalStatus.REJECTED,
            CryptoWithdrawalStatus.FAILED,
            CryptoWithdrawalStatus.CANCELLED,
        ).forEachIndexed { i, status ->
            locked(withdrawal(20L + i, status))

            assertNotCancellable { service().cancel(user, 20L + i) }
        }

        assertUntouched()
    }

    @Test
    fun `the DTO says cancellable exactly when the service would allow it`() {
        val rows =
            mapOf(
                "queued" to withdrawal(30L, CryptoWithdrawalStatus.REQUESTED),
                "under review" to
                    withdrawal(31L, CryptoWithdrawalStatus.REQUESTED).copy(holdReason = "review", reviewStartedAt = Date()),
                "held by a clock" to
                    withdrawal(32L, CryptoWithdrawalStatus.REQUESTED)
                        .copy(holdReason = "band", autoApproveAfter = Date(System.currentTimeMillis() + 3_600_000)),
                "approved once" to withdrawal(33L, CryptoWithdrawalStatus.REQUESTED).copy(approvedAt = Date()),
                "resent" to withdrawal(34L, CryptoWithdrawalStatus.REQUESTED).copy(resendCount = 1),
                "with a transaction" to withdrawal(35L, CryptoWithdrawalStatus.REQUESTED).copy(txHash = "0xdead"),
                "filed by a machine" to withdrawal(36L, CryptoWithdrawalStatus.REQUESTED, filedByAutoWithdrawal = true),
                "approved" to withdrawal(37L, CryptoWithdrawalStatus.APPROVED),
                "processing" to withdrawal(38L, CryptoWithdrawalStatus.PROCESSING),
                "completed" to withdrawal(39L, CryptoWithdrawalStatus.COMPLETED),
                "rejected" to withdrawal(40L, CryptoWithdrawalStatus.REJECTED),
                "failed" to withdrawal(41L, CryptoWithdrawalStatus.FAILED),
                "cancelled" to withdrawal(42L, CryptoWithdrawalStatus.CANCELLED),
            )

        rows.values.forEach { locked(it) }

        val service = service()
        val shown = rows.mapValues { (_, row) -> service.view(row).cancellable }
        val allowed = rows.mapValues { (_, row) -> runCatching { service.cancel(user, row.id!!) }.isSuccess }

        assertThat(shown).isEqualTo(allowed)
        // A hold is not a decision: a request waiting on a review or a clock
        // can still be called back.
        assertThat(allowed.filterValues { it }.keys).containsExactlyInAnyOrder("queued", "under review", "held by a clock")
    }
}
