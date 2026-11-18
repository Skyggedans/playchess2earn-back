package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoAutoWithdrawalRequestDto
import com.playchess2earn.chess.crypto.dto.CryptoDepositIntentRequestDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.user.AccountLockKind
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.AccountLockSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Date

/**
 * What each kind of account lock leaves of the wallet, endpoint by endpoint
 * (EG-782): a FREEZE keeps the history and the withdrawal, a BAN closes both,
 * and a deposit is refused under either.
 *
 * Each endpoint runs against mocks behind the guard, so an endpoint the guard
 * lets through may still fail further in on an unstubbed mock. That is fine:
 * the question here is only whether the LOCK refused it.
 */
class CryptoWalletLockKindTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "player", roles = listOf(UserRole.USER))
    private val authentication = mock(Authentication::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)

    private val controller: CryptoWalletController =
        mock(UserService::class.java).let { userService ->
            given(userService.getAuthenticatedUser(nn(any()))).willReturn(user)

            CryptoWalletController(
                mock(CryptoAddressService::class.java),
                mock(CryptoWithdrawalService::class.java),
                mock(CryptoWithdrawalConfirmationService::class.java),
                mock(CryptoDepositIntentService::class.java),
                mock(CryptoDepositRepository::class.java),
                CryptoProperties(
                    withdrawal = CryptoProperties.Withdrawal(confirmation = CryptoProperties.Confirmation(enabled = true)),
                ),
                mock(MoneyService::class.java),
                userService,
                mock(CryptoAutoWithdrawalService::class.java),
                mock(GeoGuard::class.java),
                mock(ResponsiblePlayPort::class.java),
                CryptoWalletLockGuard(accountLockProvider),
            )
        }

    private fun <T> nn(value: T?): T = value as T

    private fun lockedAs(kind: AccountLockKind?) {
        given(accountLockProvider.lockFor(7L)).willReturn(
            kind?.let {
                AccountLockSnapshot(reason = "r", caseId = null, lockedAt = Date(), lockedUntil = null, kind = it)
            },
        )
    }

    private fun call(endpoint: String) {
        val withdrawal =
            CryptoWithdrawalRequestDto(
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0xa",
                amount = BigDecimal("20"),
            )

        when (endpoint) {
            "GET /wallet/transactions" -> controller.transactions(authentication)
            "GET /wallet/deposits" -> controller.deposits(authentication)
            "GET /wallet/withdrawals" -> controller.withdrawals(authentication)
            "GET /wallet/withdrawal-quote" -> controller.withdrawalQuote(authentication, CryptoNetwork.ETH, BigDecimal("20"))
            "POST /wallet/withdrawal-code" -> controller.requestWithdrawalCode(authentication, withdrawal)
            "POST /wallet/withdraw" -> controller.withdraw(authentication, withdrawal)
            "GET /wallet/auto-withdrawal" -> controller.autoWithdrawal(authentication)
            "PUT /wallet/auto-withdrawal" ->
                controller.saveAutoWithdrawal(
                    authentication,
                    CryptoAutoWithdrawalRequestDto(
                        enabled = false,
                        thresholdUsd = BigDecimal("50"),
                        network = CryptoNetwork.ETH,
                        token = CryptoToken.USDT,
                        toAddress = "0xa",
                    ),
                )
            "GET /wallet/deposit-address" -> controller.depositAddress(authentication, CryptoNetwork.ETH)
            "POST /wallet/deposit-intents" ->
                controller.createDepositIntent(
                    authentication,
                    CryptoDepositIntentRequestDto(
                        network = CryptoNetwork.ETH,
                        token = CryptoToken.USDT,
                        expectedAmountUsd = BigDecimal("20"),
                    ),
                )
            else -> error("No such endpoint in this table: $endpoint")
        }
    }

    /** The lock's own refusal, or null when the lock let the call through. */
    private fun lockRefusal(endpoint: String): String? =
        when (val thrown = runCatching { call(endpoint) }.exceptionOrNull()) {
            is CodedApiException ->
                if (thrown.code == ApiErrorCode.ACCOUNT_BANNED) "banned:${thrown.statusCode.value()}" else null
            is ApiException -> if (thrown.statusCode == HttpStatus.LOCKED) "locked" else null
            else -> null
        }

    @ParameterizedTest(name = "{0}: open to no lock, open to a FREEZE, refused to a BAN")
    @MethodSource("historyAndWithdrawal")
    fun `the history and the withdrawal stay open under a freeze and close under a ban`(endpoint: String) {
        lockedAs(null)
        assertThat(lockRefusal(endpoint)).isNull()

        lockedAs(AccountLockKind.FREEZE)
        assertThat(lockRefusal(endpoint)).isNull()

        lockedAs(AccountLockKind.BAN)
        assertThat(lockRefusal(endpoint)).isEqualTo("banned:403")
    }

    @ParameterizedTest(name = "{0}: open to no lock, refused to a FREEZE and to a BAN")
    @MethodSource("deposits")
    fun `a deposit is refused under either kind of lock`(endpoint: String) {
        lockedAs(null)
        assertThat(lockRefusal(endpoint)).isNull()

        lockedAs(AccountLockKind.FREEZE)
        assertThat(lockRefusal(endpoint)).isEqualTo("locked")

        lockedAs(AccountLockKind.BAN)
        assertThat(lockRefusal(endpoint)).isEqualTo("locked")
    }

    companion object {
        @JvmStatic
        fun historyAndWithdrawal(): List<Arguments> =
            listOf(
                "GET /wallet/transactions",
                "GET /wallet/deposits",
                "GET /wallet/withdrawals",
                "GET /wallet/withdrawal-quote",
                "POST /wallet/withdrawal-code",
                "POST /wallet/withdraw",
                "GET /wallet/auto-withdrawal",
                "PUT /wallet/auto-withdrawal",
            ).map { Arguments.of(it) }

        @JvmStatic
        fun deposits(): List<Arguments> =
            listOf(
                "GET /wallet/deposit-address",
                "POST /wallet/deposit-intents",
            ).map { Arguments.of(it) }
    }
}
