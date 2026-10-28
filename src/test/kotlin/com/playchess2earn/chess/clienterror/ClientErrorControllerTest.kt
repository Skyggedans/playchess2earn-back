package com.playchess2earn.chess.clienterror

import com.playchess2earn.chess.clienterror.dto.ClientErrorBatchDto
import com.playchess2earn.chess.clienterror.dto.ClientErrorReportDto
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken

/**
 * What the controller adds to a batch: the caller as the server verified it.
 * The body's own idea of who sent it is never consulted.
 */
class ClientErrorControllerTest {
    private val service = mock(ClientErrorService::class.java)
    private val controller = ClientErrorController(service, mock(ClientErrorBeaconParser::class.java))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val batch =
        ClientErrorBatchDto(
            reports = listOf(ClientErrorReportDto(kind = "FLUTTER", message = "boom", fingerprint = "deadbeef")),
            buildId = "dev",
            platform = "web",
        )

    private fun request(
        remoteAddr: String = "10.0.0.2",
        forwardedFor: String? = null,
        userAgent: String? = "Mozilla/5.0",
    ): HttpServletRequest =
        mock(HttpServletRequest::class.java).also {
            given(it.remoteAddr).willReturn(remoteAddr)
            given(it.getHeader("X-Forwarded-For")).willReturn(forwardedFor)
            given(it.getHeader("User-Agent")).willReturn(userAgent)
        }

    private fun signedIn(userId: Long) =
        UsernamePasswordAuthenticationToken(
            UserPrincipal(User(id = userId, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER))),
            null,
            emptyList(),
        )

    private fun recordedContext(): ReportContext {
        val captor = ArgumentCaptor.forClass(ReportContext::class.java)

        verify(service).record(nn(eq(batch)), nn(captor.capture()))

        return captor.value
    }

    @Test
    fun `an anonymous caller has no user id`() {
        controller.report(batch, null, request())

        assertThat(recordedContext().userId).isNull()
    }

    @Test
    fun `a signed-in caller is recorded by the principal's id`() {
        controller.report(batch, signedIn(42L), request())

        assertThat(recordedContext().userId).isEqualTo(42L)
    }

    @Test
    fun `the address is the first forwarded hop, else the socket`() {
        controller.report(batch, null, request(forwardedFor = "203.0.113.7, 10.0.0.1"))

        assertThat(recordedContext().ip).isEqualTo("203.0.113.7")
    }

    @Test
    fun `without a proxy header the socket address is what is kept`() {
        controller.report(batch, null, request(remoteAddr = "198.51.100.3"))

        assertThat(recordedContext().ip).isEqualTo("198.51.100.3")
    }

    @Test
    fun `the user agent is cut to the column's width`() {
        // 255 is what the column can hold; SessionService's 1024 cap against
        // an identical column is the bug this does not repeat.
        controller.report(batch, null, request(userAgent = "M".repeat(600)))

        assertThat(recordedContext().userAgent).hasSize(255)
    }

    @Test
    fun `a missing user agent is null, not a crash`() {
        controller.report(batch, null, request(userAgent = null))

        assertThat(recordedContext().userAgent).isNull()
    }
}
