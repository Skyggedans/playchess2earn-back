package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

class CryptoWalletControllerTest {
    private fun controller(properties: CryptoProperties) =
        CryptoWalletController(
            mock(CryptoAddressService::class.java),
            mock(CryptoWithdrawalService::class.java),
            mock(CryptoDepositRepository::class.java),
            properties,
            mock(MoneyService::class.java),
            mock(UserService::class.java),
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
    fun `networks is empty while the wallet is dormant`() {
        assertThat(controller(CryptoProperties()).networks()).isEmpty()
    }
}
