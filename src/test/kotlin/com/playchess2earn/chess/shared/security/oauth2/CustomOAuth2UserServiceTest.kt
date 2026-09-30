package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.AuthProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.user.copy
import java.time.Instant
import java.util.Date
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.user.DefaultOAuth2User
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.dao.DataIntegrityViolationException


class CustomOAuth2UserServiceTest {

    private val userService = mock(UserService::class.java)
    private val userRepository = mock(UserRepository::class.java)

    // The delegate is what talks to Google's userinfo endpoint; stood in so no
    // HTTP call happens here.
    @Suppress("UNCHECKED_CAST")
    private val delegate = mock(OAuth2UserService::class.java) as OAuth2UserService<OAuth2UserRequest, OAuth2User>

    private val service = CustomOAuth2UserService(userService, userRepository, delegate)

    private val request = OAuth2UserRequest(
        ClientRegistration.withRegistrationId("google")
            .clientId("client-id")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("https://api.playchess2earn.com/login/oauth2/code/google")
            .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
            .tokenUri("https://oauth2.googleapis.com/token")
            .userInfoUri("https://www.googleapis.com/oauth2/v3/userinfo")
            .userNameAttributeName("sub")
            .build(),
        OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access", Instant.now(), Instant.now().plusSeconds(60)),
    )

    // Launders a Mockito matcher (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** What Google's v3 userinfo answers; `email_verified` is a JSON boolean there. */
    private fun googleAttributes(emailVerified: Any? = true): Map<String, Any> = buildMap {
        put("sub", "1234567890")
        put("name", "Alex Example")
        put("given_name", "Alex")
        put("family_name", "Example")
        put("email", "alex@x.com")
        emailVerified?.let { put("email_verified", it) }
        put("picture", "https://lh3.googleusercontent.com/a/photo")
    }

    private fun googleAnswers(attributes: Map<String, Any>) {
        given(delegate.loadUser(request)).willReturn(DefaultOAuth2User(emptySet(), attributes, "sub"))
    }

    private fun user(
        id: Long,
        provider: AuthProvider,
        enabled: Boolean = true,
        emailConfirmedAt: Date? = null,
    ) = User(
        id = id,
        email = "alex@x.com",
        nickname = "alex",
        password = if (provider == AuthProvider.LOCAL) "hashed" else null,
        provider = provider,
        roles = listOf(UserRole.USER),
        enabled = enabled,
        emailConfirmedAt = emailConfirmedAt,
    )

    // ---- the happy paths ----

    @Test
    fun `a verified address nobody has registered opens a Google account`() {
        val attributes = googleAttributes()
        val created = user(1, AuthProvider.GOOGLE, emailConfirmedAt = Date())

        googleAnswers(attributes)
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(null)
        given(userService.createOauth2User(nn(any(OAuth2UserInfo::class.java)))).willReturn(created)

        val principal = service.loadUser(request) as UserPrincipal

        assertThat(principal.user).isSameAs(created)
        assertThat(principal.attributes).isEqualTo(attributes)
        verify(userService, never()).updateOauth2User(nn(any(User::class.java)), nn(any(OAuth2UserInfo::class.java)))
    }

    @Test
    fun `a password account is linked, not refused, even before its e-mail is confirmed`() {
        // The case that used to be a 409 thrown from inside the filter chain --
        // a Whitelabel 500 on the API host and a popup that never came back.
        // What the link does to the unproven password is UserService's
        // business, and tested there.
        val local = user(1, AuthProvider.LOCAL, emailConfirmedAt = null)
        val linked = user(1, AuthProvider.LOCAL, emailConfirmedAt = Date())

        googleAnswers(googleAttributes())
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(local)
        given(userService.updateOauth2User(nn(eq(local)), nn(any(OAuth2UserInfo::class.java)))).willReturn(linked)

        val principal = service.loadUser(request) as UserPrincipal

        assertThat(principal.user).isSameAs(linked)
        verify(userService, never()).createOauth2User(nn(any(OAuth2UserInfo::class.java)))
    }

    @Test
    fun `a password account typed in capitals is linked, not duplicated`() {
        // Signed up as `Alex@X.com`; Google reports `alex@x.com`. The lookup is
        // the repository's case-insensitive one, so this is the same account
        // (EG-427) -- the lookup itself is proven on Postgres in
        // UserEmailCaseRepositoryTest.
        val local = user(1, AuthProvider.LOCAL, emailConfirmedAt = Date()).copy(email = "Alex@X.com")

        googleAnswers(googleAttributes())
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(local)
        given(userService.updateOauth2User(nn(eq(local)), nn(any(OAuth2UserInfo::class.java)))).willReturn(local)

        val principal = service.loadUser(request) as UserPrincipal

        assertThat(principal.user).isSameAs(local)
        verify(userService, never()).createOauth2User(nn(any(OAuth2UserInfo::class.java)))
    }

    @Test
    fun `an existing Google account signs in through the same bookkeeping`() {
        val existing = user(1, AuthProvider.GOOGLE, emailConfirmedAt = Date())

        googleAnswers(googleAttributes())
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(existing)
        given(userService.updateOauth2User(nn(eq(existing)), nn(any(OAuth2UserInfo::class.java)))).willReturn(existing)

        val principal = service.loadUser(request) as UserPrincipal

        assertThat(principal.user).isSameAs(existing)
        // The stub hands back the same instance, so only the call itself
        // proves the bookkeeping ran (a legacy row is confirmed by it).
        verify(userService).updateOauth2User(nn(eq(existing)), nn(any(OAuth2UserInfo::class.java)))
    }

    // ---- refusals: every one an OAuth2AuthenticationException, or the filter
    // chain turns it into a 500 and the app never hears about it ----

    @Test
    fun `an unverified address cannot open an account`() {
        googleAnswers(googleAttributes(emailVerified = false))

        val ex = assertThrows(OAuth2AuthenticationException::class.java) { service.loadUser(request) }

        assertThat(ex.error.errorCode).isEqualTo(OAuth2RefusalCodes.EMAIL_NOT_VERIFIED)
        // Linking rests on Google having proven the address, so the gate sits
        // before the lookup: nothing is created and nothing is touched.
        verifyNoInteractions(userService)
    }

    @Test
    fun `an unverified address cannot claim an existing account either`() {
        // The attack the gate exists for: open a Google account on somebody
        // else's e-mail (unverified) and sign in as them.
        googleAnswers(googleAttributes(emailVerified = false))
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(user(1, AuthProvider.LOCAL))

        val ex = assertThrows(OAuth2AuthenticationException::class.java) { service.loadUser(request) }

        assertThat(ex.error.errorCode).isEqualTo(OAuth2RefusalCodes.EMAIL_NOT_VERIFIED)
        verifyNoInteractions(userService)
    }

    @Test
    fun `a sign-up that meets a unique index is a refusal the app can show`() {
        // Two sign-ups racing for one derived nickname -- or one address --
        // both clear the availability check and meet the index on commit.
        // Thrown as it was, that is a Whitelabel 500 inside the filter chain
        // and a popup that never returns to the app (EG-428).
        googleAnswers(googleAttributes())
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(null)
        given(userService.createOauth2User(nn(any(OAuth2UserInfo::class.java))))
            .willThrow(DataIntegrityViolationException("duplicate key value violates unique constraint"))

        val ex = assertThrows(OAuth2AuthenticationException::class.java) { service.loadUser(request) }

        assertThat(ex.error.errorCode).isEqualTo(OAuth2RefusalCodes.OAUTH_FAILED)
    }

    @Test
    fun `a missing email_verified counts as unverified`() {
        googleAnswers(googleAttributes(emailVerified = null))

        val ex = assertThrows(OAuth2AuthenticationException::class.java) { service.loadUser(request) }

        assertThat(ex.error.errorCode).isEqualTo(OAuth2RefusalCodes.EMAIL_NOT_VERIFIED)
        verifyNoInteractions(userService)
    }

    @Test
    fun `a closed account does not come back to life through Google`() {
        // A Google account at `enabled = false` is a closed one only on data
        // V118 has been over: the old sign-in code never set the flag, so
        // before that backfill this row could as well be a player who signs
        // in every day. The gate leans on the migration, not the other way.
        googleAnswers(googleAttributes())
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(user(1, AuthProvider.GOOGLE, enabled = false))

        val ex = assertThrows(OAuth2AuthenticationException::class.java) { service.loadUser(request) }

        assertThat(ex.error.errorCode).isEqualTo(OAuth2RefusalCodes.ACCOUNT_DISABLED)
        verifyNoInteractions(userService)
    }
}
