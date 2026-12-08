package com.playchess2earn.chess

import com.playchess2earn.chess.crypto.CryptoNetworkMode
import com.playchess2earn.chess.crypto.CryptoNetworkModeCheck
import com.playchess2earn.chess.crypto.CryptoProperties
import com.playchess2earn.chess.onboarding.LichessProperties
import com.playchess2earn.chess.shared.security.DeviceAuthProperties
import com.playchess2earn.chess.shared.web.CorsProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.FileSystemResource
import java.io.File

/**
 * `deploy/gcp-stand/env.test.example` is what the test site boots on (EG-853),
 * and every line of it has to reach the setting it is meant for.
 *
 * A misspelt variable fails silently: the setting keeps its application.yml
 * default, which is the real site's. The test site would then hand its
 * sign-ins to playinchess.com, accept the real site's origins, or run its
 * chains under no mode at all. So the file is bound here exactly as Spring
 * binds the container's environment: as OS variables over application.yml.
 */
class TestSiteEnvTest {
    private val binder = Binder.get(environment())

    @Test
    fun `the test site runs Sepolia and Nile as TESTNET with nothing the check refuses`() {
        val crypto = binder.bindOrCreate("crypto", CryptoProperties::class.java)
        val testCredits = binder.bind("money.test-credits-enabled", Boolean::class.java).orElse(false)

        assertThat(crypto.networkMode).isEqualTo(CryptoNetworkMode.TESTNET)
        assertThat(crypto.networks.eth.enabled).isTrue()
        assertThat(crypto.networks.eth.chainId).isEqualTo(11_155_111)
        assertThat(crypto.networks.trx.enabled).isTrue()
        assertThat(crypto.networks.trx.apiUrl).isEqualTo("https://nile.trongrid.io")
        assertThat(testCredits).isTrue()
        assertThat(CryptoNetworkModeCheck.violations(crypto, testCredits)).isEmpty()
    }

    @Test
    fun `no mainnet token contract survives on the test site`() {
        val crypto = binder.bindOrCreate("crypto", CryptoProperties::class.java)
        val contracts =
            listOf(crypto.networks.eth, crypto.networks.trx)
                .flatMap { listOf(it.tokens.usdt.contractAddress, it.tokens.usdc.contractAddress) }

        assertThat(contracts).doesNotContain(*MAINNET_CONTRACTS)
    }

    @Test
    fun `sign-ins hand their tokens to the test site only`() {
        val deviceAuth = binder.bindOrCreate("device-auth", DeviceAuthProperties::class.java)
        val lichess = binder.bindOrCreate("lichess", LichessProperties::class.java)

        assertThat(deviceAuth.allowedOrigins).containsExactly(TEST_WEB)
        assertThat(deviceAuth.redirectUris.getValue("web").endpoint).isEqualTo("$TEST_WEB/auth.html")
        assertThat(lichess.allowedRedirectUris).containsExactly(TEST_WEB)
    }

    @Test
    fun `the API answers the test site's origins and none of the real site's`() {
        val cors = binder.bindOrCreate("cors", CorsProperties::class.java)

        assertThat(cors.subdomains).containsExactlyInAnyOrder(TEST_WEB, TEST_API)
    }

    @Test
    fun `links in mail and the server's own address name the test site`() {
        assertThat(binder.bind("urls.web-client", String::class.java).get()).isEqualTo(TEST_WEB)
        assertThat(binder.bind("urls.server", String::class.java).get()).isEqualTo(TEST_API)
        assertThat(binder.bind("spring.mail.domain", String::class.java).get()).isEqualTo(TEST_WEB)
    }

    @Test
    fun `uploads and identity documents go to the test site's own buckets`() {
        val bucket = binder.bind("s3.public-bucket", String::class.java).orElse("")
        val kycBucket = binder.bind("s3.private-bucket", String::class.java).orElse("")

        assertThat(listOf(bucket, kycBucket)).doesNotContain("", REAL_BUCKET, REAL_KYC_BUCKET)
    }

    @Test
    fun `sign-ins the test site cannot serve are off`() {
        assertThat(binder.bind("wallet-auth.enabled", Boolean::class.java).get()).isFalse()
        assertThat(binder.bind("telegram-miniapp.bot-token", String::class.java).orElse("")).isEmpty()
    }

    private fun environment(): StandardEnvironment {
        val variables =
            File("deploy/gcp-stand/env.test.example")
                .readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && "=" in it }
                .associate { it.substringBefore("=") to it.substringAfter("=") }
        val yaml = YamlPropertySourceLoader().load("application.yml", FileSystemResource("src/main/resources/application.yml"))

        return StandardEnvironment().apply {
            // Named as the OS environment is: only under that name does Spring
            // map FOO_BAR to foo-bar and foo.bar.
            propertySources.addFirst(
                SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables),
            )
            yaml.forEach { propertySources.addLast(it) }
        }
    }

    private companion object {
        const val TEST_WEB = "https://test.playinchess.com"
        const val TEST_API = "https://test-api.playinchess.com"

        /** application.yml's default buckets, public and private: the real site's. */
        const val REAL_BUCKET = "playinchess-public-files"
        const val REAL_KYC_BUCKET = "playinchess-private-files"

        /** application.yml's defaults: real USDT and USDC on Ethereum and TRON. */
        val MAINNET_CONTRACTS =
            arrayOf(
                "0xdAC17F958D2ee523a2206206994597C13D831ec7",
                "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48",
                "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t",
                "TEkxiTehnzSmSe2XqrBj4w32RUN966rdz8",
            )
    }
}
