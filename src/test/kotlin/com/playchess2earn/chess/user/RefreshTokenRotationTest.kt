package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.AccountStatusProvider
import com.playchess2earn.chess.session.AuthSession
import com.playchess2earn.chess.session.AuthSessionRepository
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.shared.web.RevokedSockets
import com.playchess2earn.chess.user.dto.TokenDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Duration
import java.util.UUID

/**
 * A refresh token is spent by the refresh it buys (EG-693).
 *
 * It used to stay good for its whole seven days alongside every token minted
 * from it, so a stolen one kept the thief signed in next to the owner and
 * nothing ever noticed. Now each refresh hands out a new one, and a spent one
 * coming back means two holders: the whole session is revoked, the thief's
 * tokens and the owner's alike, and the owner signs in again.
 *
 * The one presented just before the latest refresh is let through for a few
 * seconds: two tabs share the stored pair and may both refresh it at once.
 */
class RefreshTokenRotationTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = true)

    private val userRepository = mock(UserRepository::class.java)

    private val jwtProvider =
        JwtProvider(
            JwtProperties(secretKey = "k".repeat(64), accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
            userRepository,
        )

    /** The `auth_sessions` table, as far as the session service asks it. */
    private val rows = mutableMapOf<UUID, AuthSession>()

    private val authSessionRepository = mock(AuthSessionRepository::class.java)

    private val sessionService =
        SessionService(
            authSessionRepository,
            mock(TokenDenylistService::class.java),
            mock(RevokedSockets::class.java),
            AccountStatusProvider { true },
        )

    private val service =
        UserService(
            userRepository = userRepository,
            tokenRepository = mock(TokenRepository::class.java),
            passwordEncoder = mock(PasswordEncoder::class.java),
            userMapper = mock(UserMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            fileService = mock(FileService::class.java),
            jwtProvider = jwtProvider,
            userGameStatsProvider = mock(UserGameStatsProvider::class.java),
            userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java),
            sessionService = sessionService,
            accountLockProvider = mock(AccountLockProvider::class.java),
            chatMuteProvider = mock(ChatMuteProvider::class.java),
            responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
            onlinePresenceService = mock(OnlinePresenceService::class.java),
            userOnlineVisibilityProvider = mock(UserOnlineVisibilityProvider::class.java),
            userFriendshipProvider = mock(UserFriendshipProvider::class.java),
            userSeatProvider = UserSeatProvider { false },
            userSponsorProvider = UserSponsorProvider { null },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
        )

    private lateinit var signedIn: TokenDto

    @BeforeEach
    fun signIn() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user)
        given(authSessionRepository.findByIdAndUserId(nn(any(UUID::class.java)), anyLong())).willAnswer { call ->
            rows[call.arguments[0] as UUID]?.takeIf { it.userId == call.arguments[1] as Long }
        }
        given(authSessionRepository.findAllById(nn(any()))).willAnswer { call ->
            @Suppress("UNCHECKED_CAST")
            (call.arguments[0] as Iterable<UUID>).mapNotNull(rows::get)
        }
        given(authSessionRepository.save(nn(any(AuthSession::class.java)))).willAnswer { call ->
            (call.arguments[0] as AuthSession).also { rows[it.id] = it }
        }

        val sessionId = sessionService.create(7L, MockHttpServletRequest())
        val principal = UserPrincipal(user)

        signedIn =
            TokenDto(
                jwtProvider.createAccessToken(UsernamePasswordAuthenticationToken(principal, "", principal.authorities), sessionId),
                jwtProvider.createRefreshToken(sessionId),
            )
    }

    @Test
    fun `a chain of refreshes keeps the session going`() {
        val third = refresh(refresh(refresh(signedIn)))

        assertThat(refresh(third).accessToken).isNotBlank()
        assertThat(rows.values.single().revoked).isFalse()
    }

    @Test
    fun `a refresh token spent two refreshes ago is refused`() {
        refresh(refresh(signedIn))

        val ex = assertThrows(ApiException::class.java) { refresh(signedIn) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `a spent refresh token coming back revokes the session, so the tokens minted after it stop refreshing too`() {
        val latest = refresh(refresh(signedIn))

        assertThrows(ApiException::class.java) { refresh(signedIn) }

        assertThat(rows.values.single().revoked).isTrue()
        assertThrows(ApiException::class.java) { refresh(latest) }
    }

    @Test
    fun `two tabs refreshing the same pair at once both stay signed in`() {
        val first = refresh(signedIn)
        val second = refresh(signedIn)

        assertThat(refresh(first).accessToken).isNotBlank()
        assertThat(refresh(second).accessToken).isNotBlank()
        assertThat(rows.values.single().revoked).isFalse()
    }

    @Test
    fun `the refresh token spent last is refused once its grace has run out, and the session with it`() {
        val noGrace =
            SessionService(
                authSessionRepository,
                mock(TokenDenylistService::class.java),
                mock(RevokedSockets::class.java),
                AccountStatusProvider { true },
                refreshReuseGrace = Duration.ZERO,
            )
        val sessionId = rows.keys.single().toString()

        noGrace.rotate(7L, sessionId, 0, MockHttpServletRequest())

        assertThrows(ApiException::class.java) { noGrace.rotate(7L, sessionId, 0, MockHttpServletRequest()) }
        assertThat(rows.values.single().revoked).isTrue()
    }

    // Launders a Mockito matcher (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun refresh(tokens: TokenDto): TokenDto = service.updateRefreshToken(tokens, MockHttpServletRequest())
}
