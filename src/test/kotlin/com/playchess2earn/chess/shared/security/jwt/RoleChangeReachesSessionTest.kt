package com.playchess2earn.chess.shared.security.jwt

import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.copy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken

/**
 * A role an admin grants or revokes (EG-827) reaches an account's open
 * sessions on their very next request, with no sign-out and no refresh: the
 * authorities a request runs with are built from the user row as stored now,
 * never from the `role` claim minted into the access token at sign-in.
 */
class RoleChangeReachesSessionTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = true)

    private val userRepository = mock(UserRepository::class.java)

    private val jwtProvider =
        JwtProvider(
            JwtProperties(secretKey = "k".repeat(64), accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
            userRepository,
        )

    private fun tokenMintedWith(roles: List<UserRole>): String {
        val principal = UserPrincipal(user.copy(roles = roles))

        return jwtProvider.createAccessToken(UsernamePasswordAuthenticationToken(principal, "", principal.authorities), SESSION)
    }

    private fun authoritiesOf(token: String): List<String> =
        jwtProvider.getAuthentication(token)!!.authorities.map { it.authority }

    @Test
    fun `a role granted after sign-in is held on the next request made with the old token`() {
        val token = tokenMintedWith(listOf(UserRole.USER))

        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user.copy(roles = listOf(UserRole.USER, UserRole.ADMIN)))

        assertThat(authoritiesOf(token)).containsExactlyInAnyOrder("USER", "ADMIN")
    }

    @Test
    fun `a role revoked after sign-in is gone on the next request made with the old token`() {
        val token = tokenMintedWith(listOf(UserRole.USER, UserRole.ADMIN, UserRole.MODERATOR))

        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user.copy(roles = listOf(UserRole.USER)))

        assertThat(authoritiesOf(token)).containsExactly("USER")
    }

    @Test
    fun `a refresh mints its token from the stored roles too`() {
        val token = tokenMintedWith(listOf(UserRole.USER, UserRole.ADMIN))

        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user.copy(roles = listOf(UserRole.USER)))

        assertThat(jwtProvider.getAuthenticationExpiredToken(token).authorities.map { it.authority }).containsExactly("USER")
    }

    private companion object {
        const val SESSION = "5b0c6a8e-1f7e-4b8e-9d55-1d2f3c4b5a69"
    }
}
