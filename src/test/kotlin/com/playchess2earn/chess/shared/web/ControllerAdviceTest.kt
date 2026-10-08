package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.ApiExceptionDto
import com.playchess2earn.chess.shared.exception.CodedApiException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import jakarta.persistence.OptimisticLockException
import org.mockito.Mockito.mock
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.DisabledException


class ControllerAdviceTest {

    private val advice = ControllerAdvice(pushesOver(mock(SimpMessagingTemplate::class.java)))

    private fun body(response: org.springframework.http.ResponseEntity<Any>) =
        response.body as ApiExceptionDto

    @Test
    fun `a coded exception carries its machine code to the client`() {
        val response = advice.handleRestException(
            CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.EMAIL_TAKEN, "That e-mail is already registered"),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(body(response).error).isEqualTo("EMAIL_TAKEN")
    }

    @Test
    fun `a plain ApiException still answers with a null code`() {
        val response = advice.handleRestException(ApiException(HttpStatus.NOT_FOUND, "User not found"))

        assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(body(response).error).isNull()
        assertThat(body(response).message).isEqualTo("User not found")
    }

    /**
     * The security regression. This handler used to answer 400 with
     * `exception.message!!`, putting the Postgres constraint name, the table and
     * a fragment of SQL into a public response body.
     */
    @Test
    fun `a uniqueness violation answers 409 without echoing the database`() {
        val response = advice.handleDataIntegrityViolationException(
            DataIntegrityViolationException(
                "could not execute statement [ERROR: duplicate key value violates unique constraint " +
                    "\"uk_users_email\"  Detail: Key (email)=(alex@x.com) already exists.]",
            ),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(body(response).error).isEqualTo("EMAIL_TAKEN")
        assertThat(body(response).message).doesNotContain("uk_users_email")
        assertThat(body(response).message).doesNotContain("alex@x.com")
    }

    @Test
    fun `a nickname violation is told apart from an e-mail one`() {
        val response = advice.handleDataIntegrityViolationException(
            DataIntegrityViolationException("unique constraint \"uk_users_nickname\""),
        )

        assertThat(body(response).error).isEqualTo("NICKNAME_TAKEN")
    }

    @Test
    fun `an unrecognised violation is still a 409, just without a code`() {
        val response = advice.handleDataIntegrityViolationException(
            DataIntegrityViolationException("some other constraint"),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(body(response).error).isNull()
    }

    @Test
    fun `a closed account is a 403 naming the reason`() {
        val response = advice.handleAuthenticationException(DisabledException("Account is disabled"))

        assertThat(response.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(body(response).error).isEqualTo("ACCOUNT_DISABLED")
    }

    /**
     * Deliberately code-free. Naming "that password was wrong for a real account"
     * is a user-enumeration oracle, and /auth/login avoids one today.
     */
    @Test
    fun `bad credentials stay an anonymous 401`() {
        val response = advice.handleAuthenticationException(BadCredentialsException("Bad credentials"))

        assertThat(response.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(body(response).error).isNull()
        assertThat(body(response).message).isEqualTo("Unauthorized")
    }

    /**
     * A row that changed under a REST command (a forfeit claim racing the sweep,
     * say) is a conflict, not a server fault -- it used to fall through to the
     * ERROR dispatch as a 500.
     */
    @Test
    fun `a lost optimistic-lock race answers 409 without echoing the entity`() {
        val response = advice.handleOptimisticLock(OptimisticLockException("Row was updated or deleted by another transaction"))

        assertThat(response.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(body(response).message).doesNotContain("transaction")
    }

    @Test
    fun `the Spring-translated flavour is the same conflict`() {
        val response = advice.handleOptimisticLock(ObjectOptimisticLockingFailureException("UserBalance", 7L))

        assertThat(response.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(body(response).message).doesNotContain("UserBalance")
    }
}
