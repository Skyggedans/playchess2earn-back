package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.reputation.dto.AccountLockRequestDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.AccountLockKind
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import java.util.Optional

/** An admin's hand-made lock (EG-782): the kind is the decision, so it is required. */
class AccountLockAdminControllerTest {
    private val accountLockRepository = mock(AccountLockRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val controller =
        AccountLockAdminController(
            AccountLockService(accountLockRepository, userRepository),
            userRepository,
        )

    private val user = User(id = 7L, email = "p@example.com", nickname = "player", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `a request without a kind is refused by the validator`() {
        val violations =
            Validation
                .buildDefaultValidatorFactory()
                .validator
                .validate(AccountLockRequestDto(nickname = "player", reason = "Fraud"))

        assertThat(violations.map { it.propertyPath.toString() }).containsExactly("kind")
    }

    @Test
    fun `a whole request passes the validator`() {
        val violations =
            Validation
                .buildDefaultValidatorFactory()
                .validator
                .validate(AccountLockRequestDto(nickname = "player", kind = AccountLockKind.FREEZE, reason = "Review"))

        assertThat(violations).isEmpty()
    }

    @Test
    fun `a lock is written with the kind and term the admin chose, and read back`() {
        given(userRepository.findByNickname("player")).willReturn(user)
        given(userRepository.findById(7L)).willReturn(Optional.of(user))
        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L)).willReturn(emptyList())
        given(accountLockRepository.save(nn(any(AccountLock::class.java)))).willAnswer {
            val lock = it.arguments[0] as AccountLock

            AccountLock(
                id = 41L,
                user = lock.user,
                reason = lock.reason,
                lockedAt = lock.lockedAt,
                lockedUntil = lock.lockedUntil,
                kind = lock.kind,
            )
        }

        val result =
            controller.lock(
                AccountLockRequestDto(
                    nickname = "player",
                    kind = AccountLockKind.BAN,
                    reason = "Chargeback fraud",
                    lockedUntil = 1_900_000_000_000,
                ),
            )

        val captor = ArgumentCaptor.forClass(AccountLock::class.java)

        verify(accountLockRepository).save(nn(captor.capture()))
        assertThat(captor.value.kind).isEqualTo(AccountLockKind.BAN)
        assertThat(captor.value.caseId).isNull()
        assertThat(captor.value.lockedUntil?.time).isEqualTo(1_900_000_000_000)
        assertThat(result.id).isEqualTo(41L)
        assertThat(result.kind).isEqualTo(AccountLockKind.BAN)
        assertThat(result.nickname).isEqualTo("player")
        assertThat(result.lockedUntil).isEqualTo(1_900_000_000_000)
    }

    @Test
    fun `an unknown nickname is a 404`() {
        given(userRepository.findByNickname("ghost")).willReturn(null)

        assertThatThrownBy {
            controller.lock(AccountLockRequestDto(nickname = "ghost", kind = AccountLockKind.FREEZE, reason = "Review"))
        }.isInstanceOfSatisfying(ApiException::class.java) {
            assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        }
    }
}
