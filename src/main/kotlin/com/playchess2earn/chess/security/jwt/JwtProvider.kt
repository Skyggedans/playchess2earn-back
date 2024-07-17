package com.playchess2earn.chess.security.jwt

import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.repository.UserRepository
import com.playchess2earn.chess.security.UserPrincipal
import io.jsonwebtoken.ExpiredJwtException
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import jakarta.annotation.PostConstruct
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Component
import java.util.*
import javax.crypto.SecretKey

@Component
class JwtProvider(
    @Value("\${jwt.secret-key}") private val secretKey: String,
    @Value("\${jwt.access-token-expire-in-hours}") private val accessTokenExpireInHours: Long,
    @Value("\${jwt.refresh-token-expire-in-hours}") private val refreshTokenExpireInHours: Long,
    private val userRepository: UserRepository,
) {
    lateinit var key: SecretKey

    @PostConstruct
    protected fun init() {
        key = Keys.hmacShaKeyFor(secretKey.toByteArray())
    }

    fun createAccessToken(authentication: Authentication): String {
        val now = Date()
        val validity = Date(now.time + accessTokenExpireInHours * 60 * 60 * 1000)
        val user = authentication.principal as UserPrincipal

        return Jwts
            .builder()
            .signWith(key, Jwts.SIG.HS512)
            .subject(user.getName())
            .claim("role", user.authorities)
            .issuedAt(now)
            .expiration(validity)
            .compact()
    }

    fun createRefreshToken(): String {
        val now = Date()
        val validity = Date(now.time + refreshTokenExpireInHours * 60 * 60 * 1000)

        return Jwts
            .builder()
            .signWith(key, Jwts.SIG.HS512)
            .issuedAt(now)
            .expiration(validity)
            .compact()
    }

    fun validateToken(accessToken: String): Boolean {
        val claimsJws = Jwts
            .parser()
            .verifyWith(key)
            .build()
            .parseSignedClaims(accessToken)

        return !claimsJws
            .payload
            .expiration
            .before(Date())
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
            userRepository.findByEmail(email) ?: throw ApiException(HttpStatus.NOT_FOUND.value(), "User not found")

        val userPrincipal = UserPrincipal(user)

        return UsernamePasswordAuthenticationToken(userPrincipal, "", userPrincipal.authorities)
    }

    fun getAuthentication(accessToken: String): Authentication {
        val email = Jwts
            .parser()
            .verifyWith(key)
            .build()
            .parseSignedClaims(accessToken)
            .payload
            .subject

        val user =
            userRepository.findByEmail(email) ?: throw ApiException(HttpStatus.NOT_FOUND.value(), "User not found")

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