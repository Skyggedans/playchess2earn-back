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
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.StandardEnvironment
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
    private val google = DeviceAuthProperties(allowedOrigins = listOf("http://localhost:8090", "https://playchess2earn.com"))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "http://localhost:8090/auth.html",
            "https://playchess2earn.com/auth.html",
            "https://playchess2earn.com:443/auth.html",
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
            "https://playchess2earn.com:8443/auth.html",
            "https://attacker@playchess2earn.com/auth.html",
            "http://playchess2earn.com/auth.html",
            "https://playchess2earn.com.evil.example/auth.html",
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

    private fun baseList(key: String): List<String> {
        val environment = StandardEnvironment()

        YamlPropertySourceLoader()
            // By path: src/test/resources has an application.yml of its own,
            // which the classpath would serve instead.
            .load("application", FileSystemResource("src/main/resources/application.yml"))
            .forEach(environment.propertySources::addLast)

        return Binder(ConfigurationPropertySources.get(environment))
            .bind(key, Bindable.listOf(String::class.java))
            .orElse(emptyList())
    }
}
