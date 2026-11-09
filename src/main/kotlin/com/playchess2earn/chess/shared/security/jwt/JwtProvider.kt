package com.playchess2earn.chess.shared.security.jwt

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.UserRepository
import io.jsonwebtoken.ExpiredJwtException
import io.jsonwebtoken.JwtException
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Component
import java.util.*
import javax.crypto.SecretKey


@Component
class JwtProvider(
    private val jwtProps: JwtProperties,
    private val userRepository: UserRepository
) {
    val key: SecretKey = Keys.hmacShaKeyFor(jwtProps.secretKey!!.toByteArray())

    companion object {
        /** JWT claim carrying the auth-session id, shared by a session's access + refresh tokens. */
        const val SESSION_ID_CLAIM = "sid"

        /**
         * JWT claim naming the token's kind, [ACCESS_TOKEN] or [REFRESH_TOKEN].
         * Both kinds are signed with one key, so without it a signed, unexpired
         * access token passed for a refresh token too (EG-693).
         */
        const val TOKEN_TYPE_CLAIM = "typ"

        const val ACCESS_TOKEN = "access"

        const val REFRESH_TOKEN = "refresh"

        /** JWT claim carrying a refresh token's generation within its session (EG-693). */
        const val REFRESH_GENERATION_CLAIM = "gen"
    }

    fun createAccessToken(authentication: Authentication, sessionId: String): String {
        val now = Date()
        val validity = Date(now.time + jwtProps.accessTokenExpireInHours!! * 60 * 60 * 1000)
        val user = authentication.principal as UserPrincipal

        return Jwts
            .builder()
            .signWith(key, Jwts.SIG.HS512)
            .subject(user.getName())
            .claim("role", user.authorities)
            .claim(SESSION_ID_CLAIM, sessionId)
            .claim(TOKEN_TYPE_CLAIM, ACCESS_TOKEN)
            .issuedAt(now)
            .expiration(validity)
            .compact()
    }

    /** [generation] is the session's current one; a sign-in's pair starts at zero. */
    fun createRefreshToken(sessionId: String, generation: Int = 0): String {
        val now = Date()
        val validity = Date(now.time + jwtProps.refreshTokenExpireInHours!! * 60 * 60 * 1000)

        return Jwts
            .builder()
            .signWith(key, Jwts.SIG.HS512)
            .claim(SESSION_ID_CLAIM, sessionId)
            .claim(TOKEN_TYPE_CLAIM, REFRESH_TOKEN)
            .claim(REFRESH_GENERATION_CLAIM, generation)
            .issuedAt(now)
            .expiration(validity)
            .compact()
    }

    /**
     * The session id ([SESSION_ID_CLAIM]) carried by an access or refresh token,
     * or null when the token predates sessions (no claim) or is malformed. An
     * expired access token still yields its claim so the refresh flow can recover
     * the session — mirroring [getAuthenticationExpiredToken].
     */
    fun sessionIdOf(token: String): String? = try {
        Jwts
            .parser()
            .verifyWith(key)
            .build()
            .parseSignedClaims(token)
            .payload[SESSION_ID_CLAIM] as? String
    } catch (e: ExpiredJwtException) {
        e.claims[SESSION_ID_CLAIM] as? String
    } catch (_: JwtException) {
        null
    }

    /** The [REFRESH_GENERATION_CLAIM] of a signed refresh token; zero when it carries none. */
    fun refreshGenerationOf(refreshToken: String): Int = try {
        (
            Jwts
                .parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(refreshToken)
                .payload[REFRESH_GENERATION_CLAIM] as? Number
        )?.toInt() ?: 0
    } catch (_: JwtException) {
        0
    }

    /** A signed, unexpired access token: what the HTTP filter and the WebSocket handshake accept. */
    fun validateToken(accessToken: String): Boolean = typeOfLive(accessToken) == ACCESS_TOKEN

    /** A signed, unexpired refresh token: what `/auth/token` accepts, and nothing else does (EG-693). */
    fun validateRefreshToken(refreshToken: String): Boolean = typeOfLive(refreshToken) == REFRESH_TOKEN

    /** A signed, unexpired token of either kind: enough to name a session for sign-out. */
    fun isLive(token: String): Boolean = typeOfLive(token) != null

    /**
     * The [TOKEN_TYPE_CLAIM] of a signed, unexpired token, or null for any other
     * token. One minted before the claim existed reads as empty: live, so it
     * still names its session for sign-out, but refused as either kind, so its
     * holder signs in again.
     */
    private fun typeOfLive(token: String): String? = try {
        val claims =
            Jwts
                .parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .payload

        if (claims.expiration.before(Date())) null else claims[TOKEN_TYPE_CLAIM] as? String ?: ""
    } catch (_: JwtException) {
        // Malformed / expired / bad signature — treat as "not a valid token";
        // the filter then leaves the request anonymous instead of 500-ing the thread.
        null
    }

    fun getAuthenticationExpiredToken(accessToken: String): Authentication {
        val email = try {
            Jwts
                .parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(accessToken)
                .payload
                .subject
        } catch (e: ExpiredJwtException) {
            e.claims.subject
        }

        val user =
            userRepository.findByEmailIgnoringCase(email) ?: throw ApiException(
                HttpStatus.NOT_FOUND,
                "User not found"
            )

        // The password path's answer: a closed account's refresh mints nothing (EG-540).
        if (!user.enabled) throw CodedApiException.accountClosed()

        val userPrincipal = UserPrincipal(user)

        return UsernamePasswordAuthenticationToken(userPrincipal, "", userPrincipal.authorities)
    }

    /**
     * The user a live access token stands for, for the HTTP filter and the
     * WebSocket handshake. Null when that account is closed (EG-540): both
     * treat it like a revoked session's token -- an anonymous request, a guest
     * socket.
     */
    fun getAuthentication(accessToken: String): Authentication? {
        val email = Jwts
            .parser()
            .verifyWith(key)
            .build()
            .parseSignedClaims(accessToken)
            .payload
            .subject

        val user = userRepository
            .findByEmailIgnoringCase(email)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "User not found")

        if (!user.enabled) return null

        val userPrincipal = UserPrincipal(user)

        return UsernamePasswordAuthenticationToken(userPrincipal, "", userPrincipal.authorities)
    }

    fun resolveToken(request: HttpServletRequest): String? {
        val bearerToken = request.getHeader("Authorization")

        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7)
        }

        return null
    }
}