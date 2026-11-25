package com.playchess2earn.chess.shared.geo

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.AuthProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.math.BigDecimal


class GeoGuardTest {

    private val countryResolver = mock(CountryResolver::class.java)

    private fun guard(
        blocked: Set<String> = emptySet(),
        freePlayOnly: Set<String> = emptySet(),
    ) = GeoGuard(
        countryResolver,
        GeoPolicy(GeoProperties(enabled = true, blocked = blocked, freePlayOnly = freePlayOnly)),
    )

    /** A real HttpServletRequest attribute map, so memoisation is exercised. */
    private fun bindRequest(forwardedFor: String = "203.0.113.7"): HttpServletRequest {
        val request = mock(HttpServletRequest::class.java)
        val attributes = mutableMapOf<String, Any?>()

        given(request.getHeader("X-Forwarded-For")).willReturn(forwardedFor)
        given(request.remoteAddr).willReturn("10.0.0.1")
        given(request.getAttribute(anyString())).willAnswer { attributes[it.arguments[0]] }
        org.mockito.Mockito.doAnswer { attributes[it.arguments[0] as String] = it.arguments[1]; null }
            .`when`(request)
            .setAttribute(anyString(), org.mockito.ArgumentMatchers.any())

        RequestContextHolder.setRequestAttributes(ServletRequestAttributes(request))

        return request
    }

    @AfterEach
    fun clearRequest() {
        RequestContextHolder.resetRequestAttributes()
    }

    /**
     * The hot-path property: free games must not pay for a lookup, and must keep
     * working wherever free play is offered at all.
     */
    @Test
    fun `a zero stake is never gated and never resolves a country`() {
        bindRequest()

        guard(blocked = setOf("US")).requireStakesAllowed(BigDecimal.ZERO)

        verifyNoInteractions(countryResolver)
    }

    @Test
    fun `a staked game from a blocked country is refused with a code`() {
        bindRequest()
        given(countryResolver.countryOf("203.0.113.7")).willReturn("US")

        val ex = assertThrows(CodedApiException::class.java) {
            guard(blocked = setOf("US")).requireStakesAllowed(BigDecimal("5"))
        }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(ex.code).isEqualTo(ApiErrorCode.GEO_BLOCKED)
    }

    @Test
    fun `a free-play-only country gets its own code, so the client can say why`() {
        bindRequest()
        given(countryResolver.countryOf("203.0.113.7")).willReturn("DE")

        val ex = assertThrows(CodedApiException::class.java) {
            guard(freePlayOnly = setOf("DE")).requireStakesAllowed(BigDecimal("5"))
        }

        assertThat(ex.code).isEqualTo(ApiErrorCode.GEO_FREE_PLAY_ONLY)
    }

    @Test
    fun `a staked game from an allowed country passes`() {
        bindRequest()
        given(countryResolver.countryOf("203.0.113.7")).willReturn("FR")

        guard(blocked = setOf("US")).requireStakesAllowed(BigDecimal("5"))
    }

    /**
     * The invariant that must not be "hardened" away. Schedulers, STOMP handlers
     * and the matchmaking sweeper run off-request — and the sweeper COMPLETES a
     * pairing whose stake was already cleared when the search started. Denying
     * here would strand paired players with their money reserved.
     */
    @Test
    fun `with no bound request the guard allows`() {
        RequestContextHolder.resetRequestAttributes()

        guard(blocked = setOf("US")).requireStakesAllowed(BigDecimal("5"))

        verifyNoInteractions(countryResolver)
    }

    @Test
    fun `the decision is resolved once per request, however many guards run`() {
        bindRequest()
        given(countryResolver.countryOf("203.0.113.7")).willReturn("FR")

        val subject = guard()

        subject.requireStakesAllowed(BigDecimal("5"))
        subject.requireStakesAllowed(BigDecimal("7"))
        subject.requireRealMoneyAllowed()

        verify(countryResolver, times(1)).countryOf("203.0.113.7")
    }

    @Test
    fun `the first forwarded hop is what gets resolved`() {
        bindRequest(forwardedFor = "203.0.113.7, 70.41.3.18")
        given(countryResolver.countryOf("203.0.113.7")).willReturn("FR")

        guard().requireStakesAllowed(BigDecimal("5"))

        verify(countryResolver).countryOf("203.0.113.7")
    }

    /**
     * A Telegram account plays free only, wherever it is (EG-848): Telegram
     * sells digital goods for Stars alone, so the Mini App carries no money.
     * Such an account has no password and signs in only through Telegram, so
     * the account is the Mini App session.
     */
    @Test
    fun `a Telegram account is refused a staked game even from an allowed country`() {
        bindRequest()
        signIn(AuthProvider.TELEGRAM)
        given(countryResolver.countryOf("203.0.113.7")).willReturn("FR")

        val ex = assertThrows(CodedApiException::class.java) {
            guard().requireStakesAllowed(BigDecimal("5"))
        }

        assertThat(ex.code).isEqualTo(ApiErrorCode.GEO_FREE_PLAY_ONLY)
    }

    @Test
    fun `a Telegram account is refused a deposit`() {
        bindRequest()
        signIn(AuthProvider.TELEGRAM)

        val ex = assertThrows(CodedApiException::class.java) { guard().requireRealMoneyAllowed() }

        assertThat(ex.code).isEqualTo(ApiErrorCode.GEO_FREE_PLAY_ONLY)
    }

    @Test
    fun `a Telegram account still plays free games`() {
        bindRequest()
        signIn(AuthProvider.TELEGRAM)

        guard().requireStakesAllowed(BigDecimal.ZERO)
    }

    @Test
    fun `a Google account from an allowed country still plays for money`() {
        bindRequest()
        signIn(AuthProvider.GOOGLE)
        given(countryResolver.countryOf("203.0.113.7")).willReturn("FR")

        guard().requireStakesAllowed(BigDecimal("5"))
    }

    private fun signIn(provider: AuthProvider) {
        val principal =
            UserPrincipal(
                User(
                    id = 7,
                    email = "7@example.invalid",
                    nickname = "seven",
                    provider = provider,
                    roles = listOf(UserRole.USER),
                    enabled = true,
                ),
            )

        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
    }

    @AfterEach
    fun clearAuthentication() {
        SecurityContextHolder.clearContext()
    }
}
