package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoPayoutAddressDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStandingPort
import com.playchess2earn.chess.shared.kyc.KycStanding
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.geo.GeoGuard
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PostMapping
import java.math.BigDecimal
import java.time.Duration
import java.util.Date

class CryptoWalletControllerTest {
    // A real withdrawal service: the network list reports the effective minimum,
    // and that is the very rule a submission is judged by. A stub here would let
    // the two drift, which is the whole thing this is meant to prevent.
    private fun controller(properties: CryptoProperties) =
        CryptoWalletController(
            mock(CryptoAddressService::class.java),
            CryptoWithdrawalService(
                properties,
                mock(CryptoWithdrawalRepository::class.java),
                mock(MoneyService::class.java),
                mock(PayoutHoldPort::class.java),
                mock(AutoWithdrawalPauseService::class.java),
                notStarted(),
                KycProperties(),
                mock(CryptoWithdrawalConfirmationService::class.java),
            ),
            mock(CryptoWithdrawalConfirmationService::class.java),
            mock(CryptoDepositIntentService::class.java),
            mock(CryptoDepositRepository::class.java),
            properties,
            mock(MoneyService::class.java),
            mock(UserService::class.java),
            mock(CryptoAutoWithdrawalService::class.java),
            mock(GeoGuard::class.java),
            mock(ResponsiblePlayPort::class.java),
        )

    @Test
    fun `networks lists only the enabled chains, with their confirmation counts`() {
        val properties =
            CryptoProperties(
                networks =
                    CryptoProperties.Networks(
                        eth = CryptoProperties.Network(enabled = true, confirmationsRequired = 3),
                        trx = CryptoProperties.Network(enabled = false),
                    ),
            )

        val networks = controller(properties).networks()

        assertThat(networks).singleElement().satisfies({
            assertThat(it.network).isEqualTo(CryptoNetwork.ETH)
            assertThat(it.confirmationsRequired).isEqualTo(3)
            assertThat(it.supportedTokens).containsExactly(CryptoToken.USDT, CryptoToken.USDC)
        })
    }

    @Test
    fun `networks carries the fee and the minimum the withdraw form needs`() {
        val properties =
            CryptoProperties(
                networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
                withdrawal =
                    CryptoProperties.Withdrawal(
                        feeUsd = BigDecimal("1.00"),
                        minAmountUsd = BigDecimal("5.00"),
                        dailyLimitUsd = BigDecimal("1000.00"),
                    ),
            )

        assertThat(controller(properties).networks()).singleElement().satisfies({
            assertThat(it.withdrawalFeeUsd).isEqualByComparingTo("1.00")
            assertThat(it.minWithdrawalUsd).isEqualByComparingTo("5.00")
            assertThat(it.dailyWithdrawalLimitUsd).isEqualByComparingTo("1000.00")
        })
    }

    @Test
    fun `a minimum configured below the fee is reported already raised above it`() {
        // The client compares against this number directly, so it has to be the
        // effective floor rather than the raw setting.
        val properties =
            CryptoProperties(
                networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
                withdrawal =
                    CryptoProperties.Withdrawal(
                        feeUsd = BigDecimal("1.00"),
                        minAmountUsd = BigDecimal("0.50"),
                    ),
            )

        assertThat(controller(properties).networks().single().minWithdrawalUsd).isEqualByComparingTo("1.01")
    }

    @Test
    fun `an explorer link is offered only where one is configured`() {
        val properties =
            CryptoProperties(
                networks =
                    CryptoProperties.Networks(
                        eth = CryptoProperties.Network(enabled = true, explorerTxUrl = "https://etherscan.io/tx/{tx}"),
                    ),
            )

        assertThat(controller(properties).networks().single().explorerTxUrl).isEqualTo("https://etherscan.io/tx/{tx}")
        assertThat(
            controller(
                CryptoProperties(networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true))),
            ).networks().single().explorerTxUrl,
        ).isEmpty()
    }

    @Test
    fun `each network says how long a payout takes once sent`() {
        val properties =
            CryptoProperties(
                networks =
                    CryptoProperties.Networks(
                        eth = CryptoProperties.Network(enabled = true, withdrawalEtaMinutes = 5),
                        trx = CryptoProperties.Network(enabled = true, withdrawalEtaMinutes = 2),
                    ),
            )

        assertThat(controller(properties).networks().associate { it.network to it.withdrawalEtaMinutes })
            .containsEntry(CryptoNetwork.ETH, 5)
            .containsEntry(CryptoNetwork.TRX, 2)
    }

    @Test
    fun `the quote says when today's limit resets, at the same midnight the limit counts from`() {
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
        val userService = mock(UserService::class.java)
        val repository = mock(CryptoWithdrawalRepository::class.java)
        val properties = CryptoProperties(networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)))
        val since = ArgumentCaptor.forClass(Date::class.java)

        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user)
        given(repository.sumAmountUsdSince(anyLong(), nn(any()), nn(since.capture()))).willReturn(BigDecimal.ZERO)

        val controller =
            CryptoWalletController(
                mock(CryptoAddressService::class.java),
                CryptoWithdrawalService(
                    properties,
                    repository,
                    mock(MoneyService::class.java),
                    mock(PayoutHoldPort::class.java),
                    mock(AutoWithdrawalPauseService::class.java),
                    notStarted(),
                    KycProperties(),
                    mock(CryptoWithdrawalConfirmationService::class.java),
                ),
                mock(CryptoWithdrawalConfirmationService::class.java),
                mock(CryptoDepositIntentService::class.java),
                mock(CryptoDepositRepository::class.java),
                properties,
                mock(MoneyService::class.java),
                userService,
                mock(CryptoAutoWithdrawalService::class.java),
                mock(GeoGuard::class.java),
                mock(ResponsiblePlayPort::class.java),
            )

        val quote = controller.withdrawalQuote(mock(Authentication::class.java), CryptoNetwork.ETH, null)

        // The window the limit counted over opened at a UTC midnight; it closes at the next one.
        assertThat(since.allValues).isNotEmpty()
        assertThat(quote.dailyResetsAt).isEqualTo(since.allValues.first().time + Duration.ofDays(1).toMillis())
        assertThat(quote.dailyResetsAt % Duration.ofDays(1).toMillis()).isZero()
        assertThat(quote.dailyResetsAt).isGreaterThan(System.currentTimeMillis())
    }

    @Test
    fun `networks is empty while the wallet is dormant`() {
        assertThat(controller(CryptoProperties()).networks()).isEmpty()
    }

    @Test
    fun `a deposit address carries the floor the amount step validates against`() {
        // So the deposit screen can refuse an amount it must not promise,
        // without a second call. It never bounds what the chain may deliver.
        val properties =
            CryptoProperties(
                networks =
                    CryptoProperties.Networks(
                        eth = CryptoProperties.Network(enabled = true, minDepositUsd = BigDecimal("10.00")),
                    ),
            )
        val addressService = mock(CryptoAddressService::class.java)
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

        given(addressService.getUserAddresses(user)).willReturn(
            listOf(
                CryptoAddress(
                    user = user,
                    network = CryptoNetwork.ETH,
                    address = "0xdeposit",
                    derivationIndex = 1L,
                    derivationPath = "m/44'/60'/0'/0/1",
                ),
            ),
        )

        val userService = mock(UserService::class.java)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user)

        val controller =
            CryptoWalletController(
                addressService,
                mock(CryptoWithdrawalService::class.java),
                mock(CryptoWithdrawalConfirmationService::class.java),
                mock(CryptoDepositIntentService::class.java),
                mock(CryptoDepositRepository::class.java),
                properties,
                mock(MoneyService::class.java),
                userService,
                mock(CryptoAutoWithdrawalService::class.java),
                mock(GeoGuard::class.java),
                mock(ResponsiblePlayPort::class.java),
            )

        assertThat(controller.depositAddresses(mock(Authentication::class.java)))
            .singleElement()
            .satisfies({ assertThat(it.minDepositUsd).isEqualByComparingTo("10.00") })
    }

    @Test
    fun `the GET response's available addresses come from CryptoAutoWithdrawalService payoutAddresses, and nowhere else`() {
        // If the controller ever sourced this list some other way (say, from the
        // stored instruction, or by re-deriving it from deposit history), this
        // stub would go unused and the assertion below would see an empty list
        // instead of the exact two addresses handed to it here.
        val properties =
            CryptoProperties(networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)))
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
        val userService = mock(UserService::class.java)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user)

        val autoWithdrawalService = mock(CryptoAutoWithdrawalService::class.java)
        given(autoWithdrawalService.minThresholdUsd()).willReturn(BigDecimal("5.00"))

        val addresses =
            listOf(
                CryptoPayoutAddress(CryptoNetwork.ETH, CryptoToken.USDT, "0xone"),
                CryptoPayoutAddress(CryptoNetwork.ETH, CryptoToken.USDC, "0xtwo"),
            )
        given(autoWithdrawalService.payoutAddresses(user)).willReturn(addresses)

        val controller =
            CryptoWalletController(
                mock(CryptoAddressService::class.java),
                mock(CryptoWithdrawalService::class.java),
                mock(CryptoWithdrawalConfirmationService::class.java),
                mock(CryptoDepositIntentService::class.java),
                mock(CryptoDepositRepository::class.java),
                properties,
                mock(MoneyService::class.java),
                userService,
                autoWithdrawalService,
                mock(GeoGuard::class.java),
                mock(ResponsiblePlayPort::class.java),
            )

        assertThat(controller.autoWithdrawal(mock(Authentication::class.java)).availableAddresses).containsExactly(
            CryptoPayoutAddressDto(CryptoNetwork.ETH, CryptoToken.USDT, "0xone"),
            CryptoPayoutAddressDto(CryptoNetwork.ETH, CryptoToken.USDC, "0xtwo"),
        )
    }

    @Test
    fun `available addresses excludes a destination whose network has since been disabled`() {
        // Without the enabled-network filter, this would still list the TRX
        // address — a choice that is guaranteed to 400 from save() the moment
        // it is picked, since save() checks the very same cryptoProperties flag.
        val properties =
            CryptoProperties(
                networks =
                    CryptoProperties.Networks(
                        eth = CryptoProperties.Network(enabled = true),
                        trx = CryptoProperties.Network(enabled = false),
                    ),
            )
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
        val userService = mock(UserService::class.java)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user)

        val autoWithdrawalService = mock(CryptoAutoWithdrawalService::class.java)
        given(autoWithdrawalService.minThresholdUsd()).willReturn(BigDecimal("5.00"))

        given(autoWithdrawalService.payoutAddresses(user)).willReturn(
            listOf(
                CryptoPayoutAddress(CryptoNetwork.ETH, CryptoToken.USDT, "0xenabled"),
                CryptoPayoutAddress(CryptoNetwork.TRX, CryptoToken.USDT, "Tdisabled"),
            ),
        )

        val controller =
            CryptoWalletController(
                mock(CryptoAddressService::class.java),
                mock(CryptoWithdrawalService::class.java),
                mock(CryptoWithdrawalConfirmationService::class.java),
                mock(CryptoDepositIntentService::class.java),
                mock(CryptoDepositRepository::class.java),
                properties,
                mock(MoneyService::class.java),
                userService,
                autoWithdrawalService,
                mock(GeoGuard::class.java),
                mock(ResponsiblePlayPort::class.java),
            )

        assertThat(controller.autoWithdrawal(mock(Authentication::class.java)).availableAddresses).containsExactly(
            CryptoPayoutAddressDto(CryptoNetwork.ETH, CryptoToken.USDT, "0xenabled"),
        )
    }

    @Test
    fun `balance tells the two halves of pending apart`() {
        // One column holds both: the stake escrowed in a live game and the
        // withdrawal already filed. The popover names them separately, so what
        // the withdrawals claim is theirs and the rest is escrow.
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
        val userService = mock(UserService::class.java)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user)

        val moneyService = mock(MoneyService::class.java)
        given(moneyService.findBalance(user)).willReturn(
            UserBalance(user = user, availableAmount = BigDecimal("42.50"), pendingAmount = BigDecimal("54.00")),
        )
        given(moneyService.openEscrowCount(user)).willReturn(1)

        val withdrawalService = mock(CryptoWithdrawalService::class.java)
        given(withdrawalService.pendingHold(user)).willReturn(CryptoPendingHold(BigDecimal("49.00"), 1))

        val balance = balanceController(userService, moneyService, withdrawalService).balance(mock(Authentication::class.java))

        assertThat(balance.availableUsd).isEqualByComparingTo("42.50")
        assertThat(balance.pendingUsd).isEqualByComparingTo("54.00")
        assertThat(balance.escrowUsd).isEqualByComparingTo("5.00")
        assertThat(balance.escrowStakeCount).isEqualTo(1)
        assertThat(balance.pendingWithdrawalUsd).isEqualByComparingTo("49.00")
        assertThat(balance.pendingWithdrawalCount).isEqualTo(1)
        // The three buckets are the balance row, never more than it.
        assertThat(balance.escrowUsd.add(balance.pendingWithdrawalUsd)).isEqualByComparingTo(balance.pendingUsd)
    }

    @Test
    fun `escrow never reads as negative money`() {
        // A hold larger than pending means the two sources disagree — rounding,
        // or a row mid-flight. "Nothing staked" is the only honest answer;
        // minus five dollars staked is not.
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
        val userService = mock(UserService::class.java)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user)

        val moneyService = mock(MoneyService::class.java)
        given(moneyService.findBalance(user)).willReturn(
            UserBalance(user = user, availableAmount = BigDecimal("1.00"), pendingAmount = BigDecimal("10.00")),
        )

        val withdrawalService = mock(CryptoWithdrawalService::class.java)
        given(withdrawalService.pendingHold(user)).willReturn(CryptoPendingHold(BigDecimal("15.00"), 2))

        assertThat(
            balanceController(userService, moneyService, withdrawalService).balance(mock(Authentication::class.java)).escrowUsd,
        ).isEqualByComparingTo("0")
    }

    @Test
    fun `a user who has never had a balance still gets three empty buckets`() {
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
        val userService = mock(UserService::class.java)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user)

        val withdrawalService = mock(CryptoWithdrawalService::class.java)
        given(withdrawalService.pendingHold(user)).willReturn(CryptoPendingHold(BigDecimal.ZERO, 0))

        val balance =
            balanceController(userService, mock(MoneyService::class.java), withdrawalService)
                .balance(mock(Authentication::class.java))

        assertThat(balance.availableUsd).isEqualByComparingTo("0")
        assertThat(balance.escrowUsd).isEqualByComparingTo("0")
        assertThat(balance.pendingWithdrawalUsd).isEqualByComparingTo("0")
        assertThat(balance.currency).isEqualTo("USD")
    }

    @Test
    fun `a refused cancel answers 409 with WITHDRAWAL_NOT_CANCELLABLE`() {
        // Approved a moment ago, by an admin or by itself: too late to call back.
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
        val repository = mock(CryptoWithdrawalRepository::class.java)

        given(repository.findByIdForUpdate(7L)).willReturn(withdrawalOf(user, CryptoWithdrawalStatus.APPROVED))

        assertThatThrownBy { cancelController(user, repository).cancel(mock(Authentication::class.java), 7L) }
            .isInstanceOf(CodedApiException::class.java)
            .hasFieldOrPropertyWithValue("code", ApiErrorCode.WITHDRAWAL_NOT_CANCELLABLE)
            .hasFieldOrPropertyWithValue("status", HttpStatus.CONFLICT)
    }

    @Test
    fun `a successful cancel returns the CANCELLED withdrawal`() {
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
        val repository = mock(CryptoWithdrawalRepository::class.java)

        given(repository.findByIdForUpdate(7L)).willReturn(withdrawalOf(user, CryptoWithdrawalStatus.REQUESTED))
        given(repository.save(nn(any(CryptoWithdrawal::class.java)))).willAnswer { it.getArgument<CryptoWithdrawal>(0) }

        val dto = cancelController(user, repository).cancel(mock(Authentication::class.java), 7L)

        assertThat(dto.status).isEqualTo(CryptoWithdrawalStatus.CANCELLED)
        assertThat(dto.cancelledAt).isNotNull()
        assertThat(dto.cancellable).`as`("a cancelled withdrawal cannot be cancelled again").isFalse()
        assertThat(dto.queuePosition).`as`("out of the queue").isNull()
        // Where the front calls it: POST /wallet/withdrawals/{id}/cancel.
        assertThat(
            CryptoWalletController::cancel.annotations
                .filterIsInstance<PostMapping>()
                .single()
                .value,
        ).containsExactly("/withdrawals/{id}/cancel")
    }

    /** A withdrawal service as Spring wires it, over [repository], behind the wallet [user] is signed in to. */
    private fun cancelController(
        user: User,
        repository: CryptoWithdrawalRepository,
    ): CryptoWalletController {
        val userService = mock(UserService::class.java)

        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user)

        return CryptoWalletController(
            mock(CryptoAddressService::class.java),
            CryptoWithdrawalService(
                CryptoProperties(),
                repository,
                mock(MoneyService::class.java),
                mock(PayoutHoldPort::class.java),
                mock(AutoWithdrawalPauseService::class.java),
                notStarted(),
                KycProperties(),
                mock(CryptoWithdrawalConfirmationService::class.java),
            ),
            mock(CryptoWithdrawalConfirmationService::class.java),
            mock(CryptoDepositIntentService::class.java),
            mock(CryptoDepositRepository::class.java),
            CryptoProperties(),
            mock(MoneyService::class.java),
            userService,
            mock(CryptoAutoWithdrawalService::class.java),
            mock(GeoGuard::class.java),
            mock(ResponsiblePlayPort::class.java),
        )
    }

    private fun withdrawalOf(
        user: User,
        status: CryptoWithdrawalStatus,
    ) = CryptoWithdrawal(
        id = 7L,
        user = user,
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        toAddress = "0xdest",
        amount = BigDecimal("100"),
        amountUsd = BigDecimal("100"),
        feeUsd = BigDecimal("1"),
        totalChargeUsd = BigDecimal("100"),
        netAmount = BigDecimal("99"),
        status = status,
        approvedAt = if (status == CryptoWithdrawalStatus.REQUESTED) null else Date(1_700_000_000_000),
    )

    private fun balanceController(
        userService: UserService,
        moneyService: MoneyService,
        withdrawalService: CryptoWithdrawalService,
    ) = CryptoWalletController(
        mock(CryptoAddressService::class.java),
        withdrawalService,
        mock(CryptoWithdrawalConfirmationService::class.java),
        mock(CryptoDepositIntentService::class.java),
        mock(CryptoDepositRepository::class.java),
        CryptoProperties(),
        moneyService,
        userService,
        mock(CryptoAutoWithdrawalService::class.java),
        mock(GeoGuard::class.java),
        mock(ResponsiblePlayPort::class.java),
    )

    private fun <T> nn(value: T?): T = value as T

    /** A port that answers, as the real adapter does — never null. */
    private fun notStarted(): KycStandingPort =
        object : KycStandingPort {
            override fun standingFor(userId: Long) = KycStanding(KycStatus.NOT_STARTED)
        }

}
