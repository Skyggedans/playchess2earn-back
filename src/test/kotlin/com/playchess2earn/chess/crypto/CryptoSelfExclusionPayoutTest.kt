package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalQuoteDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.shared.event.SelfExclusionPayoutSettledEvent
import com.playchess2earn.chess.shared.event.SelfExclusionStartedEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.util.Optional

/**
 * The exclusion dialog promises the balance is "returned, not trapped". These
 * are the four ways that promise can go, and the three of them the design does
 * not draw.
 */
class CryptoSelfExclusionPayoutTest {
    private val autoWithdrawalService = mock(CryptoAutoWithdrawalService::class.java)
    private val withdrawalService = mock(CryptoWithdrawalService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val eventPublisher = mock(org.springframework.context.ApplicationEventPublisher::class.java)

    private val properties = CryptoProperties()

    private val payout =
        CryptoSelfExclusionPayout(
            properties,
            autoWithdrawalService,
            withdrawalService,
            moneyService,
            userRepository,
            eventPublisher,
        )

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 7L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
    private val event = SelfExclusionStartedEvent(userId = 7L, breakId = 3L, permanent = false)
    private val destination = CryptoPayoutAddress(CryptoNetwork.TRX, CryptoToken.USDT, "TPaidBefore")

    @BeforeEach
    fun setUp() {
        given(userRepository.findById(7L)).willReturn(Optional.of(user))
        given(withdrawalService.minAmountUsd(nn(any()))).willReturn(BigDecimal("5.00"))
        given(autoWithdrawalService.minThresholdUsd()).willReturn(BigDecimal("5.00"))
        given(withdrawalService.quote(nn(any()), nn(any()), nn(any())))
            .willReturn(quote(dailyRemaining = "1000"))
    }

    private fun quote(dailyRemaining: String) =
        CryptoWithdrawalQuoteDto(
            network = CryptoNetwork.TRX,
            withdrawalsEnabled = true,
            feeUsd = BigDecimal.ONE,
            minAmountUsd = BigDecimal("5.00"),
            dailyLimitUsd = BigDecimal("1000"),
            dailyRemainingUsd = BigDecimal(dailyRemaining),
            availableUsd = BigDecimal("1000"),
            maxAmountUsd = BigDecimal("1000"),
            amountUsd = null,
            netAmountUsd = null,
            valid = true,
            rejectionReason = null,
        )

    private fun balance(available: String) {
        given(moneyService.findBalance(nn(any())))
            .willReturn(UserBalance(id = 1L, user = user, availableAmount = BigDecimal(available)))
    }

    private fun paidOutBefore() {
        given(autoWithdrawalService.payoutAddresses(nn(any()))).willReturn(listOf(destination))
    }

    private fun settled(): SelfExclusionPayoutSettledEvent {
        val captor = ArgumentCaptor.forClass(SelfExclusionPayoutSettledEvent::class.java)

        verify(eventPublisher).publishEvent(nn(captor.capture()))

        return captor.value
    }

    @Test
    fun `self-exclusion files a withdrawal to the address the player was last paid out to`() {
        paidOutBefore()
        balance("10.00")
        given(withdrawalService.create(nn(any()), nn(any()), anyBoolean()))
            .willReturn(withdrawal(id = 99L))

        payout.onSelfExclusionStarted(event)

        val request = ArgumentCaptor.forClass(CryptoWithdrawalRequestDto::class.java)

        verify(withdrawalService).create(nn(any()), nn(request.capture()), anyBoolean())

        assertThat(request.value.toAddress).isEqualTo("TPaidBefore")
        assertThat(request.value.amount).isEqualByComparingTo("10.00")
        assertThat(settled().state).isEqualTo("FILED")
        assertThat(settled().withdrawalId).isEqualTo(99L)
    }

    @Test
    fun `with no address the player has been paid out to, nothing is sent and the panel is told why`() {
        given(autoWithdrawalService.payoutAddresses(nn(any()))).willReturn(emptyList())
        balance("10.00")

        payout.onSelfExclusionStarted(event)

        verify(withdrawalService, never()).create(nn(any()), nn(any()), anyBoolean())
        assertThat(settled().state).isEqualTo("NO_DESTINATION")
    }

    @Test
    fun `a balance under the payout minimum is left on the account, and named`() {
        paidOutBefore()
        balance("2.00")

        payout.onSelfExclusionStarted(event)

        verify(withdrawalService, never()).create(nn(any()), nn(any()), anyBoolean())
        assertThat(settled().state).isEqualTo("BELOW_MINIMUM")
        assertThat(settled().amountUsd).isEqualByComparingTo("2.00")
    }

    @Test
    fun `an empty balance is nothing to pay out`() {
        paidOutBefore()
        balance("0.00")

        payout.onSelfExclusionStarted(event)

        verify(withdrawalService, never()).create(nn(any()), nn(any()), anyBoolean())
        assertThat(settled().state).isEqualTo("NOTHING_TO_PAY")
    }

    @Test
    fun `the daily cap clamps the filing rather than blocking it forever`() {
        paidOutBefore()
        balance("900.00")
        given(withdrawalService.quote(nn(any()), nn(any()), nn(any())))
            .willReturn(quote(dailyRemaining = "100"))
        given(withdrawalService.create(nn(any()), nn(any()), anyBoolean()))
            .willReturn(withdrawal(id = 99L))

        payout.onSelfExclusionStarted(event)

        val request = ArgumentCaptor.forClass(CryptoWithdrawalRequestDto::class.java)

        verify(withdrawalService).create(nn(any()), nn(request.capture()), anyBoolean())

        assertThat(request.value.amount).isEqualByComparingTo("100")
    }

    @Test
    fun `a standing instruction is left behind, so the rest drains and released stakes follow`() {
        paidOutBefore()
        balance("900.00")
        given(withdrawalService.quote(nn(any()), nn(any()), nn(any())))
            .willReturn(quote(dailyRemaining = "100"))
        given(withdrawalService.create(nn(any()), nn(any()), anyBoolean()))
            .willReturn(withdrawal(id = 99L))

        payout.onSelfExclusionStarted(event)

        verify(autoWithdrawalService).save(
            user = user,
            enabled = true,
            thresholdUsd = BigDecimal("5.00"),
            network = CryptoNetwork.TRX,
            token = CryptoToken.USDT,
            toAddress = "TPaidBefore",
        )
    }

    @Test
    fun `a refused filing still leaves the standing instruction, so the money is not stranded`() {
        paidOutBefore()
        balance("10.00")
        given(withdrawalService.create(nn(any()), nn(any()), anyBoolean()))
            .willThrow(IllegalStateException("payout on hold"))

        payout.onSelfExclusionStarted(event)

        verify(autoWithdrawalService).save(
            user = user,
            enabled = true,
            thresholdUsd = BigDecimal("5.00"),
            network = CryptoNetwork.TRX,
            token = CryptoToken.USDT,
            toAddress = "TPaidBefore",
        )
    }

    private fun withdrawal(id: Long) =
        CryptoWithdrawal(
            id = id,
            user = user,
            network = CryptoNetwork.TRX,
            token = CryptoToken.USDT,
            toAddress = "TPaidBefore",
            amount = BigDecimal("10.00"),
            amountUsd = BigDecimal("10.00"),
            feeUsd = BigDecimal.ONE,
            totalChargeUsd = BigDecimal("11.00"),
            netAmount = BigDecimal("9.00"),
        )
}
