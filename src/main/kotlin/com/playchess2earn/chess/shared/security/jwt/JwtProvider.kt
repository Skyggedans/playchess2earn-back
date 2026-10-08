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
            .issuedAt(now)
            .expiration(validity)
            .compact()
    }

    fun createRefreshToken(sessionId: String): String {
        val now = Date()
        val validity = Date(now.time + jwtProps.refreshTokenExpireInHours!! * 60 * 60 * 1000)

        return Jwts
            .builder()
            .signWith(key, Jwts.SIG.HS512)
            .claim(SESSION_ID_CLAIM, sessionId)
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

    fun validateToken(accessToken: String): Boolean = try {
        !Jwts
            .parser()
            .verifyWith(key)
            .build()
            .parseSignedClaims(accessToken)
            .payload
            .expiration
            .before(Date())
    } catch (_: JwtException) {
        // Malformed / expired / bad signature — treat as "not a valid token";
        // the filter then leaves the request anonymous instead of 500-ing the thread.
        false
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