package com.playchess2earn.chess.walletauth

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.user.dto.TokenDto
import com.playchess2earn.chess.walletauth.dto.WalletNonceDto
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.web3j.crypto.Keys
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * Sign-in and sign-up by Ethereum signature (EIP-4361).
 *
 * One endpoint pair: ask for a challenge, return a signature. A known address
 * signs in; an unknown one signs up. The branch is invisible to the caller on
 * purpose -- a wallet owner does not think of themselves as "registering".
 */
@Service
class WalletAuthService(
    private val userService: UserService,
    private val userWalletRepository: UserWalletRepository,
    private val nonceStore: SiweNonceStore,
    private val sessionService: SessionService,
    private val jwtProvider: JwtProvider,
    private val properties: WalletAuthProperties,
) {
    fun challenge(
        address: String,
        origin: String?,
        clientKey: String,
    ): WalletNonceDto {
        requireEnabled()

        if (!nonceStore.allowIssue(clientKey)) {
            throw ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many sign-in attempts. Try again later.")
        }

        val domain =
            properties.domainFor(origin)
                ?: throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Wallet sign-in is not configured")

        val nonce = UUID.randomUUID().toString().replace("-", "")
        val issuedAt = Instant.now()
        val expiresAt = issuedAt.plus(properties.nonceTtl)

        val message =
            SiweMessage.build(
                domain = domain.domain,
                // Checksummed, as EIP-4361 requires -- but every comparison and
                // every stored copy is lowercased.
                address = Keys.toChecksumAddress(address),
                statement = properties.statement,
                uri = domain.uri,
                chainId = properties.chainId,
                nonce = nonce,
                issuedAt = issuedAt,
                expirationTime = expiresAt,
            )

        nonceStore.issue(nonce, message)

        return WalletNonceDto(nonce = nonce, message = message, expiresAt = expiresAt.toEpochMilli())
    }

    /**
     * Redeems a signed challenge for a session.
     *
     * Every failure answers the same 401 with the same words. A caller who gets
     * "unknown nonce" for one input and "bad signature" for another learns which
     * of their guesses was closer. A closed account is told so, the way the
     * password path tells it -- but only once the signature is proven, so that
     * answer reaches nobody but the key's holder (EG-540).
     */
    @Transactional
    fun verify(
        nonce: String,
        signature: String,
        request: HttpServletRequest,
    ): TokenDto {
        requireEnabled()

        val message = nonceStore.consume(nonce) ?: throw rejected()

        // Re-checked against the clock, not merely trusted to Redis's TTL: a
        // Redis restored from a dump, or configured without expiry, must not
        // make a week-old proof acceptable.
        val expiresAt = SiweMessage.expirationOf(message) ?: throw rejected()

        if (expiresAt.isBefore(Instant.now())) throw rejected()

        val expected = SiweMessage.addressOf(message)?.lowercase() ?: throw rejected()
        val recovered = SiweSignatureVerifier.recover(message, signature)?.lowercase() ?: throw rejected()

        // Without this anyone could sign somebody ELSE's outstanding challenge
        // and be let in as them.
        if (recovered != expected) throw rejected()

        val existing = userWalletRepository.findByAddress(recovered)

        val user =
            if (existing == null) {
                register(recovered)
            } else {
                val owner = userService.findById(existing.userId) ?: throw rejected()

                // Before the stamp and the session, so a closed account gets
                // neither. Its wallet stays linked, so it never reaches
                // [register] either: closing an account is not undone by
                // signing in again (EG-540).
                if (!owner.enabled) throw CodedApiException.accountClosed()

                userWalletRepository.save(
                    UserWallet(
                        id = existing.id,
                        userId = existing.userId,
                        address = existing.address,
                        chainId = existing.chainId,
                        linkedAt = existing.linkedAt,
                        lastUsedAt = Date(),
                    ),
                )

                owner
            }

        return issueTokens(user, request)
    }

    private fun register(address: String): User {
        val user =
            userService.createWalletUser(
                email = "$address@${properties.syntheticEmailDomain}",
                nickname = userService.availableNickname(nicknameStem(address)),
            )

        userWalletRepository.save(
            UserWallet(
                userId = user.id!!,
                address = address,
                chainId = properties.chainId,
                linkedAt = Date(),
            ),
        )

        return user
    }

    /**
     * A placeholder nickname derived from the address: `0x1234…abcd`.
     *
     * Two addresses can collide on the short form, so it goes through
     * [UserService.availableNickname], which suffixes a taken one. This is a
     * label to get the account created, not a name -- onboarding is where the
     * player picks that.
     */
    private fun nicknameStem(address: String): String = "0x" + address.substring(2, 6) + address.takeLast(4)

    /**
     * The same token pair `/auth/login` returns.
     *
     * The `Authentication` has to be synthesised: there is no password to hand
     * `AuthenticationManager`, and the signature check IS the authentication.
     * `OAuth2AuthenticationSuccessHandler` solves the same problem the same way.
     */
    private fun issueTokens(
        user: User,
        request: HttpServletRequest,
    ): TokenDto {
        val principal = UserPrincipal(user)
        val authentication = UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
        val sessionId = sessionService.create(user.id!!, request)

        return TokenDto(
            jwtProvider.createAccessToken(authentication, sessionId),
            jwtProvider.createRefreshToken(sessionId),
        )
    }

    private fun requireEnabled() {
        if (!properties.enabled) {
            throw ApiException(HttpStatus.NOT_FOUND, "Wallet sign-in is not available")
        }
    }

    private fun rejected() = ApiException(HttpStatus.UNAUTHORIZED, "Wallet signature was not accepted")
}
