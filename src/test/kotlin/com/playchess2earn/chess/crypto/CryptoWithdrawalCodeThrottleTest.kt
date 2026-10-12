package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import javax.sql.DataSource

/**
 * The withdrawal-code throttles count the codes that were really sent last
 * (EG-513).
 *
 * The resend cooldown runs from the newest code. Read as the highest id, that
 * is not the newest with two replicas: each JVM hands out ids from a block of
 * its own, so a code sent later can carry the lower id. And a code the next
 * one superseded is still a code sent this hour, for the hourly ceiling.
 */
class CryptoWithdrawalCodeThrottleTest : PostgresRepositoryTest() {
    @Autowired private lateinit var confirmations: CryptoWithdrawalConfirmationRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var dataSource: DataSource

    private lateinit var jdbc: JdbcTemplate
    private lateinit var user: User

    @BeforeEach
    fun setUp() {
        jdbc = JdbcTemplate(dataSource)
        user = users.save(User(email = "code-throttle@example.com", nickname = "codethrottle", roles = listOf(UserRole.USER)))
    }

    @Test
    fun `the resend cooldown runs from the code sent last, though an older one holds the higher id`() {
        val service = service(CryptoProperties.Confirmation(enabled = true))
        val now = Instant.now()

        // Sent ten seconds ago, on the replica whose block is lower...
        code(sentAt = now.minusSeconds(10))
        // ...and two hours ago, on the other one.
        code(sentAt = now.minus(2, ChronoUnit.HOURS))

        assertThatThrownBy { service.issue(user, request()) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.code).isEqualTo(ApiErrorCode.WITHDRAWAL_CODE_THROTTLED)
            }
    }

    @Test
    fun `a code the next one superseded still counts toward the hourly ceiling`() {
        // No cooldown, so only the ceiling stands between the requests.
        val service = service(CryptoProperties.Confirmation(enabled = true, resendCooldown = Duration.ZERO, maxPerHour = 3))

        repeat(3) {
            assertThatCode { service.issue(user, request()) }.doesNotThrowAnyException()
            settle()
        }

        assertThatThrownBy { service.issue(user, request()) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.code).isEqualTo(ApiErrorCode.WITHDRAWAL_CODE_THROTTLED)
            }
    }

    private fun service(confirmation: CryptoProperties.Confirmation) =
        CryptoWithdrawalConfirmationService(
            confirmations,
            CryptoProperties(withdrawal = CryptoProperties.Withdrawal(confirmation = confirmation)),
            BCryptPasswordEncoder(4),
            mock(ApplicationEventPublisher::class.java),
        )

    /** A spent code of [user]'s, sent at [sentAt]: written now, dated after. */
    private fun code(sentAt: Instant) {
        val saved =
            confirmations.save(
                CryptoWithdrawalConfirmation(
                    user = user,
                    codeHash = "x".repeat(60),
                    requestHash = "y".repeat(64),
                    amountUsd = BigDecimal("50"),
                    expiresAt = Date.from(sentAt.plus(10, ChronoUnit.MINUTES)),
                    consumedAt = Date.from(sentAt.plusSeconds(1)),
                ),
            )
        settle()
        jdbc.update("update crypto_withdrawal_confirmations set created_at = ? where id = ?", Timestamp.from(sentAt), saved.id)
    }

    private fun request() =
        CryptoWithdrawalRequestDto(
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            toAddress = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F",
            amount = BigDecimal("50"),
        )

    private fun settle() {
        entityManager.flush()
        entityManager.clear()
    }
}
