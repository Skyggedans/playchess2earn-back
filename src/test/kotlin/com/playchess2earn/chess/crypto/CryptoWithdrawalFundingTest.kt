package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.util.Optional

/**
 * Where a player's money came from, for the admin about to approve its way out
 * (EG-861). Every withdrawal waits for a person on the real site, and that
 * person's check is only as good as what they are shown: each deposit with a
 * link to the public explorer, and what a second chain source says about it
 * today, so a deposit that never happened on chain is caught before real
 * money leaves the hot wallet.
 */
class CryptoWithdrawalFundingTest {
    private val user = User(id = 9L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER))
    private val withdrawals = mock(CryptoWithdrawalRepository::class.java)
    private val deposits = mock(CryptoDepositRepository::class.java)
    private val properties =
        CryptoProperties(
            networks =
                CryptoProperties.Networks(
                    eth = CryptoProperties.Network(explorerTxUrl = "https://etherscan.io/tx/{tx}"),
                    trx = CryptoProperties.Network(explorerTxUrl = "https://tronscan.org/#/transaction/{tx}"),
                ),
        )

    private val withdrawal =
        CryptoWithdrawal(
            id = 5L,
            user = user,
            network = CryptoNetwork.TRX,
            token = CryptoToken.USDT,
            toAddress = "Tdest",
            amount = BigDecimal("150"),
            amountUsd = BigDecimal("150"),
            feeUsd = BigDecimal("1"),
            totalChargeUsd = BigDecimal("150"),
            netAmount = BigDecimal("149"),
        )

    private fun deposit(
        id: Long,
        network: CryptoNetwork,
        tx: String,
        usd: String,
        status: CryptoDepositStatus,
    ) = CryptoDeposit(
        id = id,
        user = user,
        address = CryptoAddress(user = user, network = network, address = "a$id", derivationIndex = id, derivationPath = "p"),
        network = network,
        token = CryptoToken.USDT,
        txHash = tx,
        logIndex = 0,
        amount = BigDecimal(usd),
        amountUsd = BigDecimal(usd),
        status = status,
    )

    private class Fixed(
        override val network: CryptoNetwork,
        private val verdict: CryptoDepositVerdict,
    ) : CryptoDepositVerifier {
        override fun verify(deposit: CryptoDeposit) = verdict
    }

    private fun funding(vararg verifiers: CryptoDepositVerifier) =
        CryptoWithdrawalFunding(withdrawals, deposits, properties, verifiers.toList())

    @Test
    fun `lists every deposit of the player with its explorer link and what the second source says today`() {
        given(withdrawals.findById(5L)).willReturn(Optional.of(withdrawal))
        given(deposits.findAllByUserIdOrderByCreatedAtDesc(9L)).willReturn(
            listOf(
                deposit(2, CryptoNetwork.TRX, "bb", "100", CryptoDepositStatus.SWEPT),
                deposit(1, CryptoNetwork.ETH, "0xaa", "60", CryptoDepositStatus.CREDITED),
            ),
        )

        val view = funding(Fixed(CryptoNetwork.TRX, CryptoDepositVerdict.MATCHES)).of(5L)

        assertThat(view.withdrawalId).isEqualTo(5L)
        assertThat(view.userId).isEqualTo(9L)
        assertThat(view.creditedUsd).isEqualByComparingTo("160")
        assertThat(view.deposits.map { it.explorerUrl })
            .containsExactly("https://tronscan.org/#/transaction/bb", "https://etherscan.io/tx/0xaa")
        assertThat(view.deposits.map { it.secondSource })
            .containsExactly("MATCHES", "NOT_CONFIGURED")
    }

    @Test
    fun `money that never arrived on chain does not count as credited`() {
        given(withdrawals.findById(5L)).willReturn(Optional.of(withdrawal))
        given(deposits.findAllByUserIdOrderByCreatedAtDesc(9L)).willReturn(
            listOf(
                deposit(3, CryptoNetwork.TRX, "cc", "500", CryptoDepositStatus.CONFIRMED),
                deposit(4, CryptoNetwork.TRX, "dd", "70", CryptoDepositStatus.CREDITED),
            ),
        )

        val view = funding(Fixed(CryptoNetwork.TRX, CryptoDepositVerdict.MISMATCH)).of(5L)

        assertThat(view.creditedUsd).isEqualByComparingTo("70")
        assertThat(view.contradicted).isTrue()
    }

    @Test
    fun `an unknown withdrawal is a 404`() {
        given(withdrawals.findById(6L)).willReturn(Optional.empty())

        assertThatThrownBy { funding().of(6L) }.hasMessageContaining("Withdrawal 6 not found")
    }
}
