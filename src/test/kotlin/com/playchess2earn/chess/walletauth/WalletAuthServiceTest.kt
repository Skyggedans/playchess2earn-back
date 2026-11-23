package com.playchess2earn.chess.walletauth

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.AuthProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.io.FileSystemResource
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.utils.Numeric
import java.time.Instant
import java.util.Date


class WalletAuthServiceTest {

    private val userService = mock(UserService::class.java)
    private val userWalletRepository = mock(UserWalletRepository::class.java)
    private val nonceStore = mock(SiweNonceStore::class.java)
    private val sessionService = mock(SessionService::class.java)
    private val jwtProvider = mock(JwtProvider::class.java)
    private val request = mock(HttpServletRequest::class.java)

    private val properties = WalletAuthProperties(
        domains = listOf(
            WalletAuthProperties.Domain("playinchess.com", "https://playinchess.com", isDefault = true),
            WalletAuthProperties.Domain("www.playinchess.com", "https://www.playinchess.com"),
            WalletAuthProperties.Domain("playchess2earn.com", "https://playchess2earn.com"),
        ),
    )

    private val service = WalletAuthService(
        userService = userService,
        userWalletRepository = userWalletRepository,
        nonceStore = nonceStore,
        sessionService = sessionService,
        jwtProvider = jwtProvider,
        properties = properties,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val owner = ECKeyPair.create(
        Numeric.toBigInt("0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80"),
    )

    private val stranger = ECKeyPair.create(
        Numeric.toBigInt("0x59c6995e998f97a5a0044966f0945389dc9e86dae88c7a8412f4603b6b78690d"),
    )

    private fun addressOf(keyPair: ECKeyPair) = "0x" + Keys.getAddress(keyPair)

    private fun message(
        keyPair: ECKeyPair = owner,
        expirationTime: Instant = Instant.now().plusSeconds(300),
    ) = SiweMessage.build(
        domain = "playinchess.com",
        address = Keys.toChecksumAddress(addressOf(keyPair)),
        statement = "Sign in",
        uri = "https://playinchess.com",
        chainId = 1,
        nonce = "n1",
        issuedAt = Instant.now(),
        expirationTime = expirationTime,
    )

    private fun sign(message: String, keyPair: ECKeyPair = owner): String {
        val signature = Sign.signPrefixedMessage(message.toByteArray(Charsets.UTF_8), keyPair)

        return Numeric.toHexString(signature.r) +
            Numeric.toHexStringNoPrefix(signature.s) +
            "%02x".format(signature.v[0].toInt() and 0xFF)
    }

    private fun user(
        id: Long,
        enabled: Boolean = true,
    ) = User(
        id = id,
        email = "${addressOf(owner)}@wallet.playchess2earn.invalid",
        nickname = "0xf39f2266",
        roles = listOf(UserRole.USER),
        enabled = enabled,
        emailConfirmedAt = Date(),
    )

    private fun stubTokens() {
        given(sessionService.create(anyLong(), nn(any(HttpServletRequest::class.java)))).willReturn("session-1")
        given(jwtProvider.createAccessToken(nn(any(Authentication::class.java)), anyString())).willReturn("access")
        given(jwtProvider.createRefreshToken(anyString(), anyInt())).willReturn("refresh")
    }

    // ---- challenge ----

    @Test
    fun `the challenge carries the checksummed address and the configured domain`() {
        given(nonceStore.allowIssue(anyString())).willReturn(true)

        val nonce = service.challenge(addressOf(owner).lowercase(), "https://playinchess.com", "1.2.3.4")

        assertThat(nonce.message).startsWith("playinchess.com wants you to sign in")
        // EIP-4361 requires the mixed-case form on the address line.
        assertThat(nonce.message).contains(Keys.toChecksumAddress(addressOf(owner)))
        verify(nonceStore).issue(nonce.nonce, nonce.message)
    }

    /**
     * The wallet DISPLAYS this domain. Echoing an unknown origin back would let
     * a phishing page mint a challenge that reads as us inside MetaMask.
     */
    @Test
    fun `an unrecognised origin falls back to the configured default`() {
        given(nonceStore.allowIssue(anyString())).willReturn(true)

        val nonce = service.challenge(addressOf(owner), "https://evil.example", "1.2.3.4")

        assertThat(nonce.message).startsWith("playinchess.com wants you to sign in")
        assertThat(nonce.message).doesNotContain("evil.example")
    }

    /** playchess2earn.com is the legacy domain (EG-789): a wallet signing in there still reads it, not the new one. */
    @Test
    fun `a challenge from the legacy domain or from www names the domain it came from`() {
        given(nonceStore.allowIssue(anyString())).willReturn(true)

        val legacy = service.challenge(addressOf(owner), "https://playchess2earn.com", "1.2.3.4")
        val www = service.challenge(addressOf(owner), "https://www.playinchess.com", "1.2.3.4")

        assertThat(legacy.message).startsWith("playchess2earn.com wants you to sign in")
        assertThat(legacy.message).contains("URI: https://playchess2earn.com")
        assertThat(www.message).startsWith("www.playinchess.com wants you to sign in")
    }

    /** What production runs: the base application.yml, with nothing from the dev profile. */
    @Test
    fun `the production config signs for the new domain by default and still for the legacy one`() {
        val sources = MutablePropertySources()

        YamlPropertySourceLoader()
            // By path: src/test/resources has an application.yml of its own.
            .load("application", FileSystemResource("src/main/resources/application.yml"))
            .forEach(sources::addLast)

        val domains =
            Binder(ConfigurationPropertySources.from(sources))
                .bind("wallet-auth.domains", Bindable.listOf(WalletAuthProperties.Domain::class.java))
                .orElse(emptyList())
        val production = WalletAuthProperties(domains = domains)

        assertThat(production.domainFor(null)?.domain).isEqualTo("playinchess.com")
        assertThat(production.domainFor("https://evil.example")?.domain).isEqualTo("playinchess.com")
        assertThat(production.domainFor("https://playinchess.com")?.domain).isEqualTo("playinchess.com")
        assertThat(production.domainFor("https://www.playinchess.com")?.domain).isEqualTo("www.playinchess.com")
        assertThat(production.domainFor("https://playchess2earn.com")?.domain).isEqualTo("playchess2earn.com")
        assertThat(domains.filter { it.isDefault }.map { it.domain }).containsExactly("playinchess.com")
    }

    @Test
    fun `a rate-limited caller gets 429 and no challenge is stored`() {
        given(nonceStore.allowIssue("1.2.3.4")).willReturn(false)

        val ex = assertThrows(ApiException::class.java) {
            service.challenge(addressOf(owner), null, "1.2.3.4")
        }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
        verify(nonceStore, never()).issue(anyString(), anyString())
    }

    // ---- verify ----

    @Test
    fun `a known address signs in without creating an account`() {
        val stored = message()
        val address = addressOf(owner).lowercase()

        given(nonceStore.consume("n1")).willReturn(stored)
        given(userWalletRepository.findByAddress(address))
            .willReturn(UserWallet(id = 9, userId = 7, address = address, chainId = 1, linkedAt = Date()))
        given(userService.findById(7)).willReturn(user(7))
        stubTokens()

        val tokens = service.verify("n1", sign(stored), request)

        assertThat(tokens.accessToken).isEqualTo("access")
        verify(userService, never()).createWalletUser(anyString(), anyString())
    }

    @Test
    fun `signing in stamps when the wallet was last used`() {
        val stored = message()
        val address = addressOf(owner).lowercase()

        given(nonceStore.consume("n1")).willReturn(stored)
        given(userWalletRepository.findByAddress(address))
            .willReturn(UserWallet(id = 9, userId = 7, address = address, chainId = 1, linkedAt = Date()))
        given(userService.findById(7)).willReturn(user(7))
        stubTokens()

        service.verify("n1", sign(stored), request)

        val captor = ArgumentCaptor.forClass(UserWallet::class.java)

        verify(userWalletRepository).save(nn(captor.capture()))
        assertThat(captor.value.id).isEqualTo(9)
        assertThat(captor.value.lastUsedAt).isNotNull()
    }

    @Test
    fun `an unknown address registers a confirmed WALLET account and links it`() {
        val stored = message()
        val address = addressOf(owner).lowercase()

        given(nonceStore.consume("n1")).willReturn(stored)
        given(userWalletRepository.findByAddress(address)).willReturn(null)
        given(userService.availableNickname(anyString())).willAnswer { it.getArgument<String>(0) }
        given(userService.createWalletUser(anyString(), anyString())).willReturn(user(7))
        stubTokens()

        service.verify("n1", sign(stored), request)

        val email = ArgumentCaptor.forClass(String::class.java)
        val nickname = ArgumentCaptor.forClass(String::class.java)

        verify(userService).createWalletUser(nn(email.capture()), nn(nickname.capture()))

        // Synthetic but unique and non-null: the JWT subject IS the e-mail.
        assertThat(email.value).isEqualTo("$address@wallet.playchess2earn.invalid")
        assertThat(nickname.value).startsWith("0x")

        val saved = ArgumentCaptor.forClass(UserWallet::class.java)

        verify(userWalletRepository).save(nn(saved.capture()))
        // Lowercase is the only comparable form; a checksummed row would never
        // match a later lookup.
        assertThat(saved.value.address).isEqualTo(address)
        assertThat(saved.value.userId).isEqualTo(7)
    }

    @Test
    fun `the derived nickname goes through the shared availability check`() {
        // A taken stem getting a suffix is UserService.availableNickname's
        // business, shared with the Google sign-up and tested there.
        val stored = message()

        given(nonceStore.consume("n1")).willReturn(stored)
        given(userWalletRepository.findByAddress(anyString())).willReturn(null)
        given(userService.availableNickname(anyString())).willReturn("0xf39f2266beef")
        given(userService.createWalletUser(anyString(), anyString())).willReturn(user(7))
        stubTokens()

        service.verify("n1", sign(stored), request)

        val stem = ArgumentCaptor.forClass(String::class.java)
        val nickname = ArgumentCaptor.forClass(String::class.java)

        verify(userService).availableNickname(nn(stem.capture()))
        verify(userService).createWalletUser(anyString(), nn(nickname.capture()))
        assertThat(stem.value).isEqualTo("0xf39f2266")
        assertThat(nickname.value).isEqualTo("0xf39f2266beef")
    }

    // ---- a closed account (EG-540) ----

    /**
     * A closed account is a soft delete: `enabled = false`, its wallet still
     * linked. The password and Google paths refuse it; this one used to sign it
     * straight back in with a fresh session. Refused with the password path's
     * own answer, which tells nothing to anyone: only the key's holder gets
     * this far.
     */
    @Test
    fun `a closed account's wallet is refused as closed, and nothing is issued or stamped`() {
        val stored = message()
        val address = addressOf(owner).lowercase()

        given(nonceStore.consume("n1")).willReturn(stored)
        given(userWalletRepository.findByAddress(address))
            .willReturn(UserWallet(id = 9, userId = 7, address = address, chainId = 1, linkedAt = Date()))
        given(userService.findById(7)).willReturn(user(7, enabled = false))
        stubTokens()

        val ex = assertThrows(CodedApiException::class.java) { service.verify("n1", sign(stored), request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(ex.code).isEqualTo(ApiErrorCode.ACCOUNT_DISABLED)
        verifyNoInteractions(sessionService, jwtProvider)
        verify(userWalletRepository, never()).save(nn(any(UserWallet::class.java)))
    }

    /**
     * The wallet stays linked to the closed account, so it opens no new one:
     * otherwise closing an account is undone by signing in again. A closed
     * account's e-mail stays taken the same way, for password and Google.
     */
    @Test
    fun `a closed account's wallet does not open a new account`() {
        val stored = message()
        val address = addressOf(owner).lowercase()

        given(nonceStore.consume("n1")).willReturn(stored)
        given(userWalletRepository.findByAddress(address))
            .willReturn(UserWallet(id = 9, userId = 7, address = address, chainId = 1, linkedAt = Date()))
        given(userService.findById(7)).willReturn(user(7, enabled = false))
        stubTokens()

        assertThrows(CodedApiException::class.java) { service.verify("n1", sign(stored), request) }

        verify(userService, never()).createWalletUser(anyString(), anyString())
    }

    // ---- refusals: one answer, no oracle ----

    @Test
    fun `a spent nonce is a 401 and issues nothing`() {
        given(nonceStore.consume("n1")).willReturn(null)

        val ex = assertThrows(ApiException::class.java) { service.verify("n1", "0xdead", request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
        verifyNoInteractions(sessionService, jwtProvider)
    }

    /**
     * Without this anyone could sign somebody else's outstanding challenge and
     * be let in as them.
     */
    @Test
    fun `a signature from a different key is refused`() {
        val stored = message()

        given(nonceStore.consume("n1")).willReturn(stored)

        val ex = assertThrows(ApiException::class.java) {
            service.verify("n1", sign(stored, keyPair = stranger), request)
        }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
        verifyNoInteractions(sessionService, jwtProvider)
    }

    /**
     * Belt and braces over the Redis TTL: a Redis restored from a dump, or one
     * configured without expiry, must not make an ancient proof acceptable.
     */
    @Test
    fun `an expired message is refused even when the store still holds it`() {
        val stored = message(expirationTime = Instant.now().minusSeconds(1))

        given(nonceStore.consume("n1")).willReturn(stored)

        val ex = assertThrows(ApiException::class.java) { service.verify("n1", sign(stored), request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
        verifyNoInteractions(sessionService, jwtProvider)
    }

    @Test
    fun `a garbage signature is refused rather than throwing`() {
        val stored = message()

        given(nonceStore.consume("n1")).willReturn(stored)

        val ex = assertThrows(ApiException::class.java) { service.verify("n1", "not-a-signature", request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `every refusal reads identically, so nothing is learned from the message`() {
        given(nonceStore.consume("spent")).willReturn(null)
        given(nonceStore.consume("wrong-key")).willReturn(message())

        val spent = assertThrows(ApiException::class.java) { service.verify("spent", "0xdead", request) }
        val wrongKey = assertThrows(ApiException::class.java) {
            service.verify("wrong-key", sign(message(), keyPair = stranger), request)
        }

        assertThat(spent.reason).isEqualTo(wrongKey.reason)
        assertThat(spent.statusCode).isEqualTo(wrongKey.statusCode)
    }

    @Test
    fun `wallet sign-in can be switched off entirely`() {
        val disabled = WalletAuthService(
            userService, userWalletRepository, nonceStore, sessionService, jwtProvider,
            properties.copy(enabled = false),
        )

        assertThat(
            assertThrows(ApiException::class.java) { disabled.challenge(addressOf(owner), null, "1.2.3.4") }.statusCode,
        ).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(
            assertThrows(ApiException::class.java) { disabled.verify("n1", "0xdead", request) }.statusCode,
        ).isEqualTo(HttpStatus.NOT_FOUND)
    }
}
