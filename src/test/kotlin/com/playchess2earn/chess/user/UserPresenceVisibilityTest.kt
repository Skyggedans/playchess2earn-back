package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.UserDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Instant

/**
 * Who is allowed to know that somebody is at the board.
 *
 * The profile used to say nothing at all about anybody but you — `active` was
 * hardcoded to an empty string for every other player — while the leaderboard
 * and the friends list had been answering the same question, under the same
 * privacy setting, the whole time.
 *
 * The distinction the whole feature turns on: a null `presence` is "this is not
 * yours to see", and is NOT the same answer as `online = false`. The profile
 * draws nothing for the first and "last seen …" for the second.
 */
class UserPresenceVisibilityTest {
    private val subjectId = 7L
    private val viewerId = 9L

    private val userRepository = mock(UserRepository::class.java)
    private val userMapper = mock(UserMapper::class.java)
    private val presence = mock(OnlinePresenceService::class.java)
    private val visibility = mock(UserOnlineVisibilityProvider::class.java)
    private val friendship = mock(UserFriendshipProvider::class.java)
    private val gameStats = mock(UserGameStatsProvider::class.java)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val service =
        UserService(
            userRepository = userRepository,
            tokenRepository = mock(TokenRepository::class.java),
            passwordEncoder = mock(org.springframework.security.crypto.password.PasswordEncoder::class.java),
            userMapper = userMapper,
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            fileService = mock(FileService::class.java),
            jwtProvider = mock(JwtProvider::class.java),
            userGameStatsProvider = gameStats,
            userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java),
            sessionService = mock(SessionService::class.java),
            accountLockProvider = mock(AccountLockProvider::class.java),
            chatMuteProvider = mock(ChatMuteProvider::class.java),
            responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
            onlinePresenceService = presence,
            userOnlineVisibilityProvider = visibility,
            userFriendshipProvider = friendship,
            userSeatProvider = UserSeatProvider { false },
            userSponsorProvider = UserSponsorProvider { null },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
        )

    private fun arrange(
        policy: AudiencePolicy,
        isFriend: Boolean = false,
        isOnline: Boolean = true,
        lastSeen: Instant? = null,
    ) {
        val user =
            User(id = subjectId, email = "s@example.com", nickname = "susanin", roles = listOf(UserRole.USER))

        given(userRepository.findByNickname("susanin")).willReturn(user)
        given(userMapper.mapToDto(nn(any(User::class.java))))
            .willReturn(UserDto(id = subjectId, nickname = "susanin", roles = emptyList()))
        given(gameStats.statsFor(anyLong())).willReturn(UserGameStats.EMPTY)

        given(visibility.onlineVisibilityFor(subjectId)).willReturn(policy)
        given(friendship.areFriends(anyLong(), anyLong())).willReturn(isFriend)
        given(presence.isOnline(subjectId)).willReturn(isOnline)
        given(presence.lastSeenAt(subjectId)).willReturn(lastSeen)
    }

    @Test
    fun `a stranger is told nothing by default`() {
        // FRIENDS is what an account that has never opened its privacy settings
        // gets, so this is the case that covers most of the player base.
        arrange(AudiencePolicy.FRIENDS)

        assertThat(service.getUser("susanin", viewerId).presence).isNull()
    }

    @Test
    fun `a signed-out visitor is told nothing by default either`() {
        arrange(AudiencePolicy.FRIENDS)

        assertThat(service.getUser("susanin", null).presence).isNull()
    }

    @Test
    fun `a friend is told, when the setting is the default`() {
        arrange(AudiencePolicy.FRIENDS, isFriend = true)

        assertThat(service.getUser("susanin", viewerId).presence?.online).isTrue()
    }

    @Test
    fun `an account that publishes its presence tells anybody, signed in or not`() {
        arrange(AudiencePolicy.EVERYONE)

        assertThat(service.getUser("susanin", viewerId).presence?.online).isTrue()
        assertThat(service.getUser("susanin", null).presence?.online).isTrue()
    }

    @Test
    fun `NOBODY outranks a friendship`() {
        arrange(AudiencePolicy.NOBODY, isFriend = true)

        assertThat(service.getUser("susanin", viewerId).presence).isNull()
    }

    @Test
    fun `you can always see your own, whatever you set`() {
        arrange(AudiencePolicy.NOBODY)

        assertThat(service.getUser("susanin", subjectId).presence?.online).isTrue()
    }

    @Test
    fun `a hidden profile is never even asked whether it is online`() {
        // Not decoration: the refusal has to come before the lookup, or a
        // timing difference answers the question the policy just refused.
        arrange(AudiencePolicy.NOBODY)

        service.getUser("susanin", viewerId)

        verify(presence, never()).isOnline(anyLong())
        verify(presence, never()).lastSeenAt(anyLong())
    }

    @Test
    fun `an offline account carries when it was last here`() {
        val at = Instant.parse("2026-08-27T18:30:00Z")

        arrange(AudiencePolicy.EVERYONE, isOnline = false, lastSeen = at)

        val presenceDto = service.getUser("susanin", viewerId).presence

        assertThat(presenceDto?.online).isFalse()
        assertThat(presenceDto?.lastSeenAt).isEqualTo(at.toEpochMilli())
    }

    @Test
    fun `a stamp survives being written to JSON`() {
        // The one thing every other test here cannot see. This application
        // registers no JSR-310 module, so an `Instant` on a DTO serialises to a
        // 500 the moment the field is non-null — and it is null for everybody
        // who is online, which is everybody a green suite would notice. The
        // whole endpoint died the first time somebody offline was looked at.
        val at = Instant.parse("2026-08-27T18:30:00Z")

        arrange(AudiencePolicy.EVERYONE, isOnline = false, lastSeen = at)

        // Deliberately a bare mapper, mirroring production, which registers no
        // JSR-310 module — do not swap in a configured one here. The assertion
        // survives that anyway: it demands a bare integer, and an `Instant`
        // does not serialise to one under any module.
        val json = ObjectMapper().writeValueAsString(service.getUser("susanin", viewerId))

        assertThat(json).contains("\"lastSeenAt\":${at.toEpochMilli()}")
    }

    @Test
    fun `an account with no stamp serialises as a null, not an exception`() {
        // The `?.toEpochMilli()` path. Dropping the `?` compiles nowhere, but
        // reaching for the stamp before the null check would NPE here and
        // nowhere else.
        arrange(AudiencePolicy.EVERYONE, isOnline = false, lastSeen = null)

        val json = ObjectMapper().writeValueAsString(service.getUser("susanin", viewerId))

        assertThat(json).contains("\"lastSeenAt\":null")
    }

    @Test
    fun `a payload with no stamp serialises too`() {
        arrange(AudiencePolicy.EVERYONE, isOnline = true)

        val json = ObjectMapper().writeValueAsString(service.getUser("susanin", viewerId))

        assertThat(json).contains("\"online\":true")
    }

    @Test
    fun `an account that is online carries no last-seen stamp`() {
        // The stamp is written when a session opens as well as when one closes,
        // so for a connected account it reads as the start of their newest
        // session — "last seen 20 minutes ago" under a green dot.
        arrange(AudiencePolicy.EVERYONE, isOnline = true, lastSeen = Instant.parse("2026-08-27T18:30:00Z"))

        val presenceDto = service.getUser("susanin", viewerId).presence

        assertThat(presenceDto?.online).isTrue()
        assertThat(presenceDto?.lastSeenAt).isNull()
    }

    @Test
    fun `an account nobody has ever seen carries no stamp rather than a wrong one`() {
        arrange(AudiencePolicy.EVERYONE, isOnline = false, lastSeen = null)

        val presenceDto = service.getUser("susanin", viewerId).presence

        assertThat(presenceDto?.online).isFalse()
        assertThat(presenceDto?.lastSeenAt).isNull()
    }
}
