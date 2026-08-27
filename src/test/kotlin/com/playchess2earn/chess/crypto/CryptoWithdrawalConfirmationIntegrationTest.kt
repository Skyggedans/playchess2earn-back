package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * The attempt counter, proven against a real transaction manager.
 *
 * This exists because the unit test could not see the bug it is here to stop.
 * `verifyAndConsume` writes the increment and then throws; with the throw inside
 * its own transaction, that transaction rolled back on the way out and took the
 * counter with it. Every guess left `attempts` at zero — the limit silently did
 * not exist, and a six-digit code was worth brute-forcing.
 *
 * A mocked repository shows `save` being called and says nothing about whether
 * it survived. Only a real proxy and a real commit can tell the two apart, so
 * that is what this runs against.
 *
 * NOT_SUPPORTED on the class: `@DataJpaTest` would otherwise wrap each test in
 * its own rolled-back transaction, and the thing under test is precisely what
 * survives a rollback.
 */
@Import(
    CryptoWithdrawalConfirmationService::class,
    CryptoWithdrawalConfirmationIntegrationTest.Config::class,
)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CryptoWithdrawalConfirmationIntegrationTest : PostgresRepositoryTest() {
    @TestConfiguration
    class Config {
        @Bean
        fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder(4)

        @Bean
        fun cryptoProperties() =
            CryptoProperties(
                withdrawal =
                    CryptoProperties.Withdrawal(
                        confirmation = CryptoProperties.Confirmation(enabled = true, maxAttempts = 3),
                    ),
            )

        @Bean
        fun eventPublisher(): ApplicationEventPublisher = mock(ApplicationEventPublisher::class.java)
    }

    @Autowired private lateinit var service: CryptoWithdrawalConfirmationService

    @Autowired private lateinit var confirmations: CryptoWithdrawalConfirmationRepository

    @Autowired private lateinit var users: UserRepository

    private lateinit var user: User

    private fun request(amount: String = "50") =
        CryptoWithdrawalRequestDto(
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            toAddress = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F",
            amount = BigDecimal(amount),
        )

    private fun live() = confirmations.findFirstByUserIdAndConsumedAtIsNull(user.id!!)

    @BeforeEach
    fun setUp() {
        confirmations.deleteAll()
        users.deleteAll()

        user =
            users.save(
                User(email = "probe@example.com", nickname = "probe", roles = listOf(UserRole.USER)),
            )
    }

    @Test
    fun `every wrong guess is counted, and the count survives the refusal`() {
        service.issue(user, request())

        assertThat(live()?.attempts).isEqualTo(0)

        assertThatThrownBy { service.verifyAndConsume(user, request(), "000000") }
            .isInstanceOf(CodedApiException::class.java)

        // The whole point. Zero here means the refusal rolled the increment back
        // and the attempt limit does not exist.
        assertThat(live()?.attempts).isEqualTo(1)

        assertThatThrownBy { service.verifyAndConsume(user, request(), "000001") }
            .isInstanceOf(CodedApiException::class.java)

        assertThat(live()?.attempts).isEqualTo(2)
    }

    @Test
    fun `the last allowed guess spends the code`() {
        service.issue(user, request())

        repeat(3) { guess ->
            assertThatThrownBy { service.verifyAndConsume(user, request(), "00000$guess") }
                .isInstanceOf(CodedApiException::class.java)
        }

        // Nothing live is left: a further guess has no challenge to guess at.
        assertThat(live()).isNull()
        assertThat(confirmations.findAll().single().attempts).isEqualTo(3)
    }

    @Test
    fun `an expiry is recorded rather than rolled back`() {
        // The same trap on the other branch: the code is spent on the way out,
        // and a rollback would leave it usable.
        service.issue(user, request())

        val challenge = live()!!

        confirmations.save(challenge.copy().let {
            CryptoWithdrawalConfirmation(
                id = challenge.id,
                user = user,
                codeHash = challenge.codeHash,
                requestHash = challenge.requestHash,
                amountUsd = challenge.amountUsd,
                expiresAt = java.util.Date(System.currentTimeMillis() - 1000),
            )
        })

        assertThatThrownBy { service.verifyAndConsume(user, request(), "000000") }
            .isInstanceOf(CodedApiException::class.java)

        assertThat(live()).isNull()
    }
}
