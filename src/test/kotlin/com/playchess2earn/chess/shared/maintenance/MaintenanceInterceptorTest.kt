package com.playchess2earn.chess.shared.maintenance

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder

class MaintenanceInterceptorTest {
    private val response = mock(HttpServletResponse::class.java)

    /** No window open, so the config flag alone decides — as it did before. */
    private val state = mock(MaintenanceStatePort::class.java)

    private fun interceptor(enabled: Boolean = true) =
        MaintenanceInterceptor(MaintenancePolicy(MaintenanceProperties(enabled = enabled), state))

    private fun requestTo(uri: String): HttpServletRequest =
        mock(HttpServletRequest::class.java).also { given(it.requestURI).willReturn(uri) }

    @Test
    fun `switched off, every request passes`() {
        assertThat(interceptor(enabled = false).preHandle(requestTo("/lobby"), response, Any()))
            .isTrue()
    }

    @Test
    fun `switched on, an ordinary request is refused with the maintenance code`() {
        assertThatThrownBy { interceptor().preHandle(requestTo("/lobby"), response, Any()) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                assertThat(it.code).isEqualTo(ApiErrorCode.MAINTENANCE)
            }
    }

    /**
     * The status endpoint above all: refuse that one and the client can never
     * learn WHY it is being refused, which is the whole point of the screen.
     */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "/maintenance/status", "/", "/error", "/actuator/health", "/actuator/prometheus", "/client-errors",
            // The operator's look at the boot-time repairs, taken behind the wall.
            "/admin/backfills", "/admin/backfills/42", "/admin/backfills/seriesscore/dry-run",
        ],
    )
    fun `the paths that must survive an outage still answer`(uri: String) {
        assertThat(interceptor().preHandle(requestTo(uri), response, Any())).isTrue()
    }

    /** A path that merely starts with the same letters is not the status endpoint. */
    @Test
    fun `a lookalike path is still refused`() {
        assertThatThrownBy { interceptor().preHandle(requestTo("/maintenance/status/x"), response, Any()) }
            .isInstanceOf(CodedApiException::class.java)
    }

    /**
     * The deploy canary plays its game behind the wall, before real players
     * are let back in — that is the point of a canary. Its accounts carry
     * SERVICE; a plain USER behind the wall is still refused.
     */
    @Test
    fun `a service account passes the wall`() {
        signedInAs(UserRole.USER, UserRole.SERVICE)

        assertThat(interceptor().preHandle(requestTo("/lobby"), response, Any())).isTrue()
    }

    @Test
    fun `a signed-in player does not`() {
        signedInAs(UserRole.USER)

        assertThatThrownBy { interceptor().preHandle(requestTo("/lobby"), response, Any()) }
            .isInstanceOf(CodedApiException::class.java)
    }

    @AfterEach
    fun signOut() = SecurityContextHolder.clearContext()

    private fun signedInAs(vararg roles: UserRole) {
        val principal = UserPrincipal(User(id = 1L, email = "c@pc2e.local", nickname = "canary", roles = roles.toList()))

        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
    }
}
