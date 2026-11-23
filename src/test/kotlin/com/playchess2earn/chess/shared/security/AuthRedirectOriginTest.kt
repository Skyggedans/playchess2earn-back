package com.playchess2earn.chess.shared.security

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.onboarding.LichessClient
import com.playchess2earn.chess.onboarding.LichessLinkService
import com.playchess2earn.chess.onboarding.LichessProperties
import com.playchess2earn.chess.onboarding.LinkedChessAccountRepository
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.mock
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.io.FileSystemResource
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.net.URI

/**
 * Where a sign-in may send its tokens (EG-697).
 *
 * The Google callback and the lichess link both take the client's
 * `redirect_uri` and check it against an allow-list of origins, but compared
 * scheme and host only. With `http://localhost` on the production list, a
 * crafted sign-in link naming any port on the victim's machine had their
 * access and refresh tokens handed to whatever process listened there.
 */
class AuthRedirectOriginTest {
    private val google =
        DeviceAuthProperties(
            allowedOrigins = listOf("http://localhost:8090", "https://playinchess.com", "https://playchess2earn.com"),
        )

    @ParameterizedTest
    @ValueSource(
        strings = [
            "http://localhost:8090/auth.html",
            "https://playinchess.com/auth.html",
            "https://playinchess.com:443/auth.html",
            "https://playchess2earn.com/auth.html",
        ],
    )
    fun `a listed origin takes the tokens`(url: String) {
        assertThat(google.isAllowedRedirectUri(url)).isTrue()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "http://localhost:4444/auth.html",
            "http://localhost/auth.html",
            "https://playinchess.com:8443/auth.html",
            "https://attacker@playinchess.com/auth.html",
            "http://playinchess.com/auth.html",
            "https://playinchess.com.evil.example/auth.html",
            "https://playchess2earn.com:8443/auth.html",
            "not a url",
        ],
    )
    fun `any other origin, another port of a listed host included, takes nothing`(url: String) {
        assertThat(google.isAllowedRedirectUri(url)).isFalse()
    }

    /** What the dev profile lists for localhost: a Flutter web run picks its own port. */
    @Test
    fun `an origin listed with a port wildcard takes any port of that host`() {
        val dev = DeviceAuthProperties(allowedOrigins = listOf("http://localhost:*"))

        assertThat(dev.isAllowedRedirectUri("http://localhost:61234/auth.html")).isTrue()
        assertThat(dev.isAllowedRedirectUri("https://localhost:61234/auth.html")).isFalse()
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun `the lichess link refuses another port of a listed host before it stores anything`() {
        val service =
            LichessLinkService(
                mock(LichessClient::class.java),
                mock(LinkedChessAccountRepository::class.java),
                mock(UserService::class.java),
                mock(RedisTemplate::class.java) as RedisTemplate<String, Any>,
                ObjectMapper(),
                LichessProperties(allowedRedirectUris = listOf("http://localhost:8090")),
            )
        val user = User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = true)

        val ex = assertThrows(ApiException::class.java) { service.start(user, "http://localhost:4444/auth.html") }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    /** The base config is what production runs; localhost and the localdev name belong to the dev profile. */
    @Test
    fun `the production allow-lists name no local origin`() {
        val listed = baseList("device-auth.allowed-origins") + baseList("lichess.allowed-redirect-uris")
        val hosts = listed.map { URI(it.removeSuffix(":*")).host }

        assertThat(listed).isNotEmpty()
        assertThat(hosts).noneMatch { it == "localhost" || it == "127.0.0.1" || it.startsWith("localdev.") }
    }

    /**
     * playinchess.com is the product's domain (EG-789); playchess2earn.com is
     * the legacy one, and a sign-in started there must still get its tokens
     * back while the domain is moved.
     */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "https://playinchess.com/auth.html",
            "https://www.playinchess.com/auth.html",
            "https://playchess2earn.com/auth.html",
        ],
    )
    fun `the production allow-lists take both the new domain and the legacy one`(url: String) {
        val production = DeviceAuthProperties(allowedOrigins = baseList("device-auth.allowed-origins"))

        assertThat(production.isAllowedRedirectUri(url)).isTrue()
        // What LichessLinkService checks its redirect_uri with.
        assertThat(isAllowedRedirectOrigin(url, baseList("lichess.allowed-redirect-uris"))).isTrue()
    }

    @Test
    fun `the production sign-in sends the web client back to the new domain by default`() {
        assertThat(baseValue("device-auth.redirect-uris.web.endpoint")).isEqualTo("https://playinchess.com/auth.html")
    }

    /** A `${VAR:default}` resolves to its default: the yaml is the only source, the machine's environment is not. */
    private fun baseValue(key: String): String? {
        val sources = baseSources()

        return Binder(ConfigurationPropertySources.from(sources), PropertySourcesPlaceholdersResolver(sources))
            .bind(key, String::class.java)
            .orElse(null)
    }

    private fun baseList(key: String): List<String> =
        Binder(ConfigurationPropertySources.from(baseSources()))
            .bind(key, Bindable.listOf(String::class.java))
            .orElse(emptyList())

    private fun baseSources(): MutablePropertySources {
        val sources = MutablePropertySources()

        YamlPropertySourceLoader()
            // By path: src/test/resources has an application.yml of its own,
            // which the classpath would serve instead.
            .load("application", FileSystemResource("src/main/resources/application.yml"))
            .forEach(sources::addLast)

        return sources
    }
}
