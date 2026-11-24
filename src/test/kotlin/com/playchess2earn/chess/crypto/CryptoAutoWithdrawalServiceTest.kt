package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalQuoteDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.shared.event.AutoWithdrawalFiledEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.AccountLockKind
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.AccountLockSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.util.Date

class CryptoAutoWithdrawalServiceTest {
    private val autoWithdrawalRepository = mock(CryptoAutoWithdrawalRepository::class.java)
    private val withdrawalRepository = mock(CryptoWithdrawalRepository::class.java)
    private val withdrawalService = mock(CryptoWithdrawalService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)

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
            walletLockGuard = CryptoWalletLockGuard(accountLockProvider),
        )

    private fun completed(
        address: String,
        token: CryptoToken = CryptoToken.USDT,
        network: CryptoNetwork = CryptoNetwork.ETH,
    ) = CryptoWithdrawal(
        id = 1L,
        user = user,
        network = network,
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
        network: CryptoNetwork = CryptoNetwork.ETH,
        token: CryptoToken = CryptoToken.USDT,
    ) = service.save(
        user = user,
        enabled = enabled,
        thresholdUsd = BigDecimal(threshold),
        network = network,
        token = token,
        toAddress = address,
    )

    private fun whitelist(
        vararg addresses: String,
        network: CryptoNetwork = CryptoNetwork.ETH,
    ) {
        given(withdrawalRepository.findAllByUserIdAndStatus(1L, CryptoWithdrawalStatus.COMPLETED))
            .willReturn(addresses.map { completed(it, network = network) })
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
    fun `a sub-cent threshold is refused rather than silently rounded`() {
        // The column is numeric(18,2), matching the ledger's own precision. A
        // sub-cent threshold like 5.005 computes an excess like 94.9950, and
        // reserveForWithdrawal writes that into available/pending columns that
        // round independently — minting a cent of residue on every trigger.
        // Refused rather than rounded, so what gets stored is never a value
        // the caller did not actually ask for.
        whitelist("0xa")

        assertThatThrownBy { save(threshold = "5.005") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("sub-cent")

        verify(autoWithdrawalRepository, never()).save(nn(any()))
    }

    @Test
    fun `a threshold with a trailing-zero third decimal is accepted and normalized to scale 2`() {
        // 5.0500 carries no sub-cent information at all — it equals 5.05 to
        // the cent — so it must not be refused the way 5.005 is. What is
        // stored has to be exactly scale 2, matching the column, or the same
        // residue this guard exists to prevent could still enter through a
        // value like 5.0500 that nominally "passes".
        whitelist("0xa")

        given(autoWithdrawalRepository.findByUserId(1L)).willReturn(null)
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        val saved = save(threshold = "5.0500")

        assertThat(saved.thresholdUsd).isEqualByComparingTo("5.05")
        assertThat(saved.thresholdUsd.scale()).isEqualTo(2)
    }

    @Test
    fun `a whole-dollar threshold is stored at exactly scale 2`() {
        whitelist("0xa")

        given(autoWithdrawalRepository.findByUserId(1L)).willReturn(null)
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        val saved = save(threshold = "50")

        assertThat(saved.thresholdUsd.scale()).isEqualTo(2)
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

    @Test
    fun `an instruction is never stored for an account without a verified identity`() {
        // No scheduler passes an identity check, so an instruction that could
        // only ever be refused is not taken in the first place (EG-843).
        whitelist("0xa")
        given(withdrawalService.requireIdentityFor(user, BigDecimal("50.00"), CryptoWithdrawalOrigin.AUTO_INSTRUCTION))
            .willThrow(CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.KYC_REQUIRED, "Verify your identity to withdraw"))

        assertThatThrownBy { save() }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.code).isEqualTo(ApiErrorCode.KYC_REQUIRED)
            }

        verify(autoWithdrawalRepository, never()).save(nn(any()))
    }

    @Test
    fun `turning an instruction off needs no identity`() {
        given(withdrawalService.requireIdentityFor(nn(any()), nn(any()), nn(any())))
            .willThrow(CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.KYC_REQUIRED, "Verify your identity to withdraw"))
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        assertThat(save(enabled = false).enabled).isFalse()
    }

    @Test
    fun `disabling with a non-positive threshold stores the minimum instead of failing`() {
        // The client sends 0 for an empty threshold field. The column forbids a
        // non-positive value, so a disable request must not write the caller's
        // threshold verbatim — it must keep a positive one, or the off switch
        // 400s and the instruction stays enabled.
        given(autoWithdrawalRepository.findByUserId(1L)).willReturn(null)
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        val saved = save(threshold = "0", enabled = false)

        assertThat(saved.thresholdUsd).isGreaterThan(BigDecimal.ZERO)
    }

    @Test
    fun `disabling an existing instruction keeps its own threshold, not the minimum`() {
        // The real-world case: an already-enabled instruction with its own
        // threshold is switched off by a request carrying 0 (the client's
        // empty-field value for a hidden field). The stored threshold must
        // survive the disable — a regression that dropped the
        // existing?.thresholdUsd fallback and always used minThresholdUsd()
        // would pass every other test in this file unnoticed.
        val existing =
            CryptoAutoWithdrawal(
                id = 42L,
                user = user,
                enabled = true,
                thresholdUsd = BigDecimal("250"),
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0xa",
            )

        given(autoWithdrawalRepository.findByUserId(1L)).willReturn(existing)
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        val saved = save(threshold = "0", enabled = false)

        assertThat(saved.thresholdUsd).isEqualByComparingTo(BigDecimal("250"))
    }

    @Test
    fun `a disabled network is refused`() {
        whitelist("0xa", network = CryptoNetwork.TRX)

        assertThatThrownBy { save(network = CryptoNetwork.TRX, address = "0xa") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("not enabled")
    }

    @Test
    fun `an address whitelisted for a different token is refused`() {
        whitelist("0xa") // token defaults to USDT

        assertThatThrownBy { save(token = CryptoToken.USDC) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("already been paid out")
    }

    @Test
    fun `an existing instruction is updated in place, not duplicated`() {
        whitelist("0xa")

        val existing =
            CryptoAutoWithdrawal(
                id = 42L,
                user = user,
                enabled = true,
                thresholdUsd = BigDecimal("20"),
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0xa",
            )

        given(autoWithdrawalRepository.findByUserId(1L)).willReturn(existing)
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        val saved = save()

        assertThat(saved.id).isEqualTo(42L)
    }

    private fun instruction(
        threshold: String = "50",
        enabled: Boolean = true,
    ) = CryptoAutoWithdrawal(
        id = 9L,
        user = user,
        enabled = enabled,
        thresholdUsd = BigDecimal(threshold),
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        toAddress = "0xa",
    )

    private fun balance(available: String) {
        given(moneyService.findBalance(user))
            .willReturn(UserBalance(user = user, availableAmount = BigDecimal(available), pendingAmount = BigDecimal.ZERO))
    }

    // runFor reads only dailyRemainingUsd off the quote; the rest of the DTO is
    // filler so the fixture compiles.
    private fun allowance(remaining: String) {
        given(withdrawalService.quote(nn(eq(user)), nn(any()), isNull()))
            .willReturn(
                CryptoWithdrawalQuoteDto(
                    network = CryptoNetwork.ETH,
                    withdrawalsEnabled = true,
                    feeUsd = BigDecimal("1"),
                    minAmountUsd = BigDecimal("5"),
                    dailyLimitUsd = BigDecimal("1000"),
                    dailyRemainingUsd = BigDecimal(remaining),
                    availableUsd = BigDecimal.ZERO,
                    maxAmountUsd = BigDecimal.ZERO,
                    amountUsd = null,
                    netAmountUsd = null,
                    valid = true,
                    rejectionReason = null,
                    dailyResetsAt = 0,
                ),
            )
    }

    @Test
    fun `the excess over the threshold is what gets filed`() {
        balance("180")
        allowance("1000")
        given(withdrawalService.create(nn(eq(user)), nn(any()), nn(eq(CryptoWithdrawalOrigin.AUTO_INSTRUCTION)))).willReturn(completed("0xa"))

        service.runFor(instruction(threshold = "50"))

        val captor = ArgumentCaptor.forClass(CryptoWithdrawalRequestDto::class.java)

        verify(withdrawalService).create(nn(eq(user)), nn(captor.capture()), nn(eq(CryptoWithdrawalOrigin.AUTO_INSTRUCTION)))
        assertThat(captor.value.network).isEqualTo(CryptoNetwork.ETH)
        assertThat(captor.value.token).isEqualTo(CryptoToken.USDT)
        assertThat(captor.value.toAddress).isEqualTo("0xa")
        assertThat(captor.value.amount).isEqualByComparingTo(BigDecimal("130"))
    }

    @Test
    fun `an excess under the withdrawal minimum files nothing and waits`() {
        // The flat fee comes out of the amount, so a tiny excess would be eaten
        // by it. It accumulates until it clears the floor instead.
        balance("52")
        allowance("1000")

        assertThat(service.runFor(instruction(threshold = "50"))).isNull()

        verify(withdrawalService, never()).create(nn(any()), nn(any()), nn(any()))
    }

    @Test
    fun `a balance at the threshold files nothing`() {
        balance("50")
        allowance("1000")

        assertThat(service.runFor(instruction(threshold = "50"))).isNull()

        verify(withdrawalService, never()).create(nn(any()), nn(any()), nn(any()))
    }

    @Test
    fun `the excess is clamped to the remaining daily allowance`() {
        // create() would refuse the whole excess outright, and the next tick
        // would compute that same refused amount again — the instruction would
        // never fire. Clamped, it drains over however many ticks the daily cap
        // takes to catch up.
        balance("5000")
        allowance("200")
        given(withdrawalService.create(nn(eq(user)), nn(any()), nn(eq(CryptoWithdrawalOrigin.AUTO_INSTRUCTION)))).willReturn(completed("0xa"))

        service.runFor(instruction(threshold = "100"))

        val captor = ArgumentCaptor.forClass(CryptoWithdrawalRequestDto::class.java)

        verify(withdrawalService).create(nn(eq(user)), nn(captor.capture()), nn(eq(CryptoWithdrawalOrigin.AUTO_INSTRUCTION)))
        assertThat(captor.value.amount).isEqualByComparingTo(BigDecimal("200"))

        // Pinned separately from the amount above: publishing the raw excess
        // (4900) instead of the clamped, actually-filed figure (200) would
        // leave this assertion — and every other test in the file — green,
        // because nothing else observes what the event carries.
        verify(eventPublisher).publishEvent(
            AutoWithdrawalFiledEvent(
                userId = 1L,
                amountUsd = BigDecimal("200"),
                autoApproved = false,
                // The bell has to be able to reach this very request.
                withdrawalId = 1L,
            ),
        )
    }

    @Test
    fun `a clamped excess under the minimum files nothing`() {
        // The floor applies after the clamp: an allowance too small to clear it
        // must wait rather than file a withdrawal too small to be worth sending.
        balance("500")
        allowance("3")

        assertThat(service.runFor(instruction(threshold = "100"))).isNull()

        verify(withdrawalService, never()).create(nn(any()), nn(any()), nn(any()))
    }

    @Test
    fun `a banned owner's instruction files nothing, while a frozen owner's still drains the excess`() {
        balance("180")
        allowance("1000")
        given(withdrawalService.create(nn(eq(user)), nn(any()), nn(eq(CryptoWithdrawalOrigin.AUTO_INSTRUCTION)))).willReturn(completed("0xa"))
        given(accountLockProvider.lockFor(1L)).willReturn(lock(AccountLockKind.BAN))

        assertThat(service.runFor(instruction(threshold = "50"))).isNull()
        verify(withdrawalService, never()).create(nn(any()), nn(any()), nn(any()))

        given(accountLockProvider.lockFor(1L)).willReturn(lock(AccountLockKind.FREEZE))

        assertThat(service.runFor(instruction(threshold = "50"))).isNotNull()
    }

    private fun lock(kind: AccountLockKind) =
        AccountLockSnapshot(
            reason = "r",
            caseId = null,
            lockedAt = Date(),
            lockedUntil = null,
            kind = kind,
        )

    @Test
    fun `a disabled instruction is never acted on`() {
        // A balance well over the threshold, so if the enabled check were gone
        // the only thing stopping a filing would be an accident, not a guard.
        balance("500")
        allowance("1000")

        assertThat(service.runFor(instruction(enabled = false))).isNull()

        verify(withdrawalService, never()).create(nn(any()), nn(any()), nn(any()))
    }

    @Test
    fun `a user with no ledger row files nothing`() {
        given(moneyService.findBalance(user)).willReturn(null)

        assertThat(service.runFor(instruction())).isNull()

        verify(withdrawalService, never()).create(nn(any()), nn(any()), nn(any()))
    }

    @Test
    fun `money that moves says so`() {
        // A payout the owner never hears about is the failure this prevents.
        balance("180")
        allowance("1000")
        given(withdrawalService.create(nn(eq(user)), nn(any()), nn(eq(CryptoWithdrawalOrigin.AUTO_INSTRUCTION)))).willReturn(completed("0xa"))

        service.runFor(instruction(threshold = "50"))

        verify(eventPublisher).publishEvent(
            AutoWithdrawalFiledEvent(
                userId = 1L,
                amountUsd = BigDecimal("130"),
                autoApproved = false,
                // The bell has to be able to reach this very request.
                withdrawalId = 1L,
            ),
        )
    }

    @Test
    fun `nothing filed means nothing announced`() {
        balance("52")
        allowance("1000")

        service.runFor(instruction(threshold = "50"))

        verify(eventPublisher, never()).publishEvent(nn(any(AutoWithdrawalFiledEvent::class.java)))
    }

    @Test
    fun `an auto-approved filing says so`() {
        // create() auto-approves under the configured threshold with no
        // fair-play hold open. Approval is not a send, but the owner still
        // needs to be told which of the two states their filing is in.
        balance("180")
        allowance("1000")
        given(withdrawalService.create(nn(eq(user)), nn(any()), nn(eq(CryptoWithdrawalOrigin.AUTO_INSTRUCTION))))
            .willReturn(completed("0xa").copy(status = CryptoWithdrawalStatus.APPROVED))

        service.runFor(instruction(threshold = "50"))

        verify(eventPublisher).publishEvent(
            AutoWithdrawalFiledEvent(
                userId = 1L,
                amountUsd = BigDecimal("130"),
                autoApproved = true,
                // The bell has to be able to reach this very request.
                withdrawalId = 1L,
            ),
        )
    }

    @Test
    fun `a filing still awaiting review says so`() {
        balance("180")
        allowance("1000")
        given(withdrawalService.create(nn(eq(user)), nn(any()), nn(eq(CryptoWithdrawalOrigin.AUTO_INSTRUCTION))))
            .willReturn(completed("0xa").copy(status = CryptoWithdrawalStatus.REQUESTED))

        service.runFor(instruction(threshold = "50"))

        verify(eventPublisher).publishEvent(
            AutoWithdrawalFiledEvent(
                userId = 1L,
                amountUsd = BigDecimal("130"),
                autoApproved = false,
                // The bell has to be able to reach this very request.
                withdrawalId = 1L,
            ),
        )
    }
}
