package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoPayoutAddressDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.geo.GeoGuard
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.security.core.Authentication
import java.math.BigDecimal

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
            ),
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

    private fun <T> nn(value: T?): T = value as T
}
