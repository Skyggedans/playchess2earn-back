package com.playchess2earn.chess.onboarding

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.onboarding.dto.LichessStartResponse
import com.playchess2earn.chess.onboarding.dto.LinkedAccountDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.Date

/**
 * Lichess account linking via OAuth2 Authorization-Code + PKCE. Implemented as a
 * manual flow (not a Spring Security `ClientRegistration`) because this links an
 * account for an ALREADY-authenticated user rather than logging one in — the
 * existing `oauth2Login` machinery mints app tokens and is keyed by email, which
 * lichess does not provide. The browser round-trip runs on the client; the server
 * holds the PKCE verifier (in Redis, keyed by `state`) and does the token
 * exchange, so a lichess access token never touches the client.
 */
@Service
class LichessLinkService(
    private val lichessClient: LichessClient,
    private val linkedAccountRepository: LinkedChessAccountRepository,
    private val userService: UserService,
    private val redisTemplate: RedisTemplate<String, Any>,
    private val objectMapper: ObjectMapper,
    private val properties: LichessProperties,
) {
    /** Server-held PKCE state, bound to the user and the exact redirect_uri. */
    private data class PkceState(
        val userId: Long,
        val codeVerifier: String,
        val redirectUri: String,
    )

    private val secureRandom = SecureRandom()

    /** Begin linking: return the lichess authorize URL and stash the PKCE state. */
    fun start(
        user: User,
        redirectUri: String,
    ): LichessStartResponse {
        val userId = user.id ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")

        if (!isAllowedRedirect(redirectUri)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "redirect_uri is not allowed")
        }

        val codeVerifier = randomUrlSafe(32)
        val state = randomUrlSafe(24)

        redisTemplate.opsForValue().set(
            stateKey(state),
            objectMapper.writeValueAsString(PkceState(userId, codeVerifier, redirectUri)),
            Duration.ofMinutes(properties.stateTtlMinutes),
        )

        val authorizeUrl =
            UriComponentsBuilder
                .fromUriString(properties.authorizeUrl)
                .queryParam("response_type", "code")
                .queryParam("client_id", properties.clientId)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("code_challenge", codeChallenge(codeVerifier))
                .queryParam("code_challenge_method", "S256")
                .queryParam("state", state)
                .encode()
                .build()
                .toUriString()

        return LichessStartResponse(authorizeUrl = authorizeUrl, state = state)
    }

    /** Finish linking: validate the state, exchange the code, persist the verified link. */
    @Transactional
    fun complete(
        user: User,
        code: String,
        state: String,
    ): LinkedAccountDto {
        val userId = user.id ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")

        val raw =
            redisTemplate.opsForValue().get(stateKey(state)) as? String
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "Authorization expired or invalid")

        redisTemplate.delete(stateKey(state))

        val pkce = objectMapper.readValue(raw, PkceState::class.java)

        if (pkce.userId != userId) {
            throw ApiException(HttpStatus.FORBIDDEN, "Authorization does not belong to this user")
        }

        val token = lichessClient.exchangeToken(code, pkce.codeVerifier, pkce.redirectUri)
        val account = lichessClient.account(token.accessToken)
        val username = account.username

        if (linkedAccountRepository.existsByPlatformAndExternalUsernameIgnoreCaseAndStatusAndUserIdNot(
                LinkedPlatform.LICHESS,
                username,
                LinkStatus.VERIFIED,
                userId,
            )
        ) {
            throw ApiException(HttpStatus.CONFLICT, "This lichess account is already linked to another player")
        }

        val ratings = account.perfs
        val existing = linkedAccountRepository.findByUserIdAndPlatform(userId, LinkedPlatform.LICHESS)

        val row =
            (
                existing?.copy(
                    status = LinkStatus.VERIFIED,
                    externalUsername = username,
                    verifiedAt = Date(),
                    challengeToken = null,
                    challengeIssuedAt = null,
                ) ?: LinkedChessAccount(
                    userId = userId,
                    platform = LinkedPlatform.LICHESS,
                    externalUsername = username,
                    status = LinkStatus.VERIFIED,
                    verifiedAt = Date(),
                )
            ).copy(
                title = account.title,
                ratingBullet = ratings.bullet?.rating,
                ratingBlitz = ratings.blitz?.rating,
                ratingRapid = ratings.rapid?.rating,
                ratingClassical = ratings.classical?.rating,
                gamesBullet = ratings.bullet?.games,
                gamesBlitz = ratings.blitz?.games,
                gamesRapid = ratings.rapid?.games,
                gamesClassical = ratings.classical?.games,
            )

        val saved = linkedAccountRepository.save(row)

        // The saved User is not needed: no later write in this flow chains on it.
        val _ = userService.linkLichess(user, username, account.title)

        return saved.toDto()
    }

    private fun isAllowedRedirect(redirectUri: String): Boolean {
        val parsed = runCatching { URI(redirectUri) }.getOrNull() ?: return false

        return properties.allowedRedirectUris.any { allowed ->
            val a = runCatching { URI(allowed) }.getOrNull() ?: return@any false
            parsed.scheme == a.scheme && parsed.host == a.host
        }
    }

    private fun randomUrlSafe(bytes: Int): String {
        val buffer = ByteArray(bytes)
        secureRandom.nextBytes(buffer)

        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer)
    }

    private fun codeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))

        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun stateKey(state: String): String = "$KEY_PREFIX$state"

    companion object {
        private const val KEY_PREFIX = "onboarding:lichess:pkce:"
    }
}
