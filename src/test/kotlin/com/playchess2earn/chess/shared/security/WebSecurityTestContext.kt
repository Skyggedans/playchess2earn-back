package com.playchess2earn.chess.shared.security

import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationEntryPoint
import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationFilter
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.shared.security.oauth2.CustomOAuth2UserService
import com.playchess2earn.chess.shared.security.oauth2.GoogleOAuthResolver
import com.playchess2earn.chess.shared.security.oauth2.OAuth2AuthenticationFailureHandler
import com.playchess2earn.chess.shared.security.oauth2.OAuth2AuthenticationSuccessHandler
import com.playchess2earn.chess.shared.security.oauth2.RedisOAuth2AuthorizationRequestRepository
import com.playchess2earn.chess.shared.web.CorsProperties
import jakarta.servlet.Filter
import jakarta.servlet.http.HttpServletRequest
import org.mockito.Mockito.mock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.servlet.config.annotation.EnableWebMvc

/**
 * The app's real HTTP security chain, and nothing else of the app.
 *
 * The suite otherwise has no Spring context, and the STOMP rules get by
 * without one because `buildMessageAuthorization` takes a builder. The HTTP
 * rules cannot: `authorizeHttpRequests` only exists on an `HttpSecurity`, and
 * only Spring hands one out. So this is the smallest context that builds
 * [WebSecurityConfig] as the app does — no Boot auto-configuration, no
 * database, no Redis. Its collaborators are stand-ins, except the two that
 * decide what an anonymous request meets: the JWT filter (real, so a request
 * with no token passes through it the way it does in the app, where a mocked
 * filter would swallow the request) and the entry point (real, so a refusal
 * is the 401 a client sees).
 *
 * Import it next to the controllers a test needs; a request with no
 * controller behind it ends in a 404, which still says the chain let it
 * through.
 */
@Configuration
@EnableWebMvc
@Import(WebSecurityConfig::class)
class WebSecurityTestContext {
    @Bean
    fun corsProperties() = CorsProperties(subdomains = listOf("http://localhost"))

    @Bean
    fun customOAuth2UserService(): CustomOAuth2UserService = mock(CustomOAuth2UserService::class.java)

    @Bean
    fun oAuth2AuthenticationSuccessHandler(): OAuth2AuthenticationSuccessHandler = mock(OAuth2AuthenticationSuccessHandler::class.java)

    @Bean
    fun oAuth2AuthenticationFailureHandler(): OAuth2AuthenticationFailureHandler = mock(OAuth2AuthenticationFailureHandler::class.java)

    @Bean
    fun googleOAuthResolver(): GoogleOAuthResolver = mock(GoogleOAuthResolver::class.java)

    @Bean
    fun redisOAuth2AuthorizationRequestRepository(): RedisOAuth2AuthorizationRequestRepository =
        mock(RedisOAuth2AuthorizationRequestRepository::class.java)

    /**
     * A request with no [ROLES_HEADER] carries no token, so the provider is
     * never asked anything and the caller stays anonymous. One that has it is
     * signed in with exactly the roles it names, which is how a rule meant for
     * an admin gets its admin without a token to mint or a user table to seed.
     */
    @Bean
    fun jwtAuthenticationFilter() = JwtAuthenticationFilter(testJwtProvider(), mock(TokenDenylistService::class.java))

    @Bean
    fun jwtAuthenticationEntryPoint() = JwtAuthenticationEntryPoint()

    /** `oauth2Login` refuses to configure without one. */
    @Bean
    fun clientRegistrationRepository(): ClientRegistrationRepository =
        InMemoryClientRegistrationRepository(
            CommonOAuth2Provider.GOOGLE
                .getBuilder("google")
                .clientId("test")
                .clientSecret("test")
                .build(),
        )

    /**
     * The app's `authenticationManager` bean is built from whatever user
     * lookup the context offers, and with none at all it comes back null.
     */
    @Bean
    fun userDetailsService() = UserDetailsService { throw UsernameNotFoundException(it) }
}

/** The header a test sets to be signed in; its value is the caller's roles, comma-separated. */
const val ROLES_HEADER = "X-Test-Roles"

/** Adds the header that signs a request in with [roles], as the real filter would from a token. */
fun MockHttpServletRequestBuilder.signedInAs(vararg roles: String): MockHttpServletRequestBuilder =
    header(ROLES_HEADER, roles.joinToString(","))

private fun testJwtProvider(): JwtProvider =
    mock(JwtProvider::class.java) { call ->
        when (call.method.name) {
            // The "token" is the roles themselves.
            "resolveToken" -> (call.arguments[0] as HttpServletRequest).getHeader(ROLES_HEADER)
            "validateToken" -> true
            "getAuthentication" ->
                UsernamePasswordAuthenticationToken(
                    "test-caller",
                    "",
                    (call.arguments[0] as String).split(",").map(::SimpleGrantedAuthority),
                )
            else -> null
        }
    }

/** MockMvc with the security chain in front of the dispatcher, where the container puts it in the app. */
fun securedMvc(context: WebApplicationContext): MockMvc =
    MockMvcBuilders
        .webAppContextSetup(context)
        .addFilters<DefaultMockMvcBuilder>(context.getBean("springSecurityFilterChain", Filter::class.java))
        .build()
