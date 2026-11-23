package com.playchess2earn.chess.player

import com.playchess2earn.chess.follow.FollowRepository
import com.playchess2earn.chess.friend.FriendRepository
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.PlayingSeatRow
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.PresenceProperties
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.domain.Specification
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * What a catalog row says about a player, with the database mocked away.
 *
 * Two things are load-bearing here and neither is visible in a repository test:
 * which badge the row shows, and which presence a given viewer is allowed to
 * see. The presence gate is deliberately asymmetric, and "asymmetric" is one
 * refactor away from "leaks" — so both halves are pinned.
 */
class PlayerServiceTest {
    private val userRepository = mock(UserRepository::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val followRepository = mock(FollowRepository::class.java)
    private val friendRepository = mock(FriendRepository::class.java)
    private val userSettingsRepository = mock(UserSettingsRepository::class.java)
    private val playerStatsRepository = mock(PlayerStatsRepository::class.java)
    private val playerStatsReadRepository = mock(PlayerStatsReadRepository::class.java)
    private val onlinePresenceService = mock(OnlinePresenceService::class.java)

    private val clock = Clock.fixed(Instant.parse("2026-08-23T12:00:00Z"), ZoneOffset.UTC)

    private val zoe = user(1, "zugzwang_zoe", rating = 2176, title = "WIM")
    private val rook = user(2, "rook_lift", rating = 1700)

    @Test
    fun `the badge is the verified title, not the tier the rating earns`() {
        // 2176 is inside the FM band; her verified WIM has to win.
        val row = rowsFor(listOf(zoe)).single()

        assertThat(row.title).isEqualTo("WIM")
    }

    @Test
    fun `an untitled account falls back to the tier its rating earns`() {
        val row = rowsFor(listOf(user(3, "club_player", rating = 1950))).single()

        assertThat(row.title).isEqualTo("CM")
    }

    @Test
    fun `a playing row is playing for everyone, and carries the board to open`() {
        // Her onlineVisibility is FRIENDS and the viewer is anonymous: an
        // asymmetric gate is the only reason this is not OFFLINE.
        given(gameRepository.findPlayingSeats(nn(any()))).willReturn(listOf(seat(1, "g1")))

        val row = rowsFor(listOf(zoe)).single()

        assertThat(row.presence).isEqualTo(PlayerPresence.PLAYING)
        assertThat(row.currentGameId).isEqualTo("g1")
    }

    @Test
    fun `a connected stranger reads offline while their visibility is friends-only`() {
        given(onlinePresenceService.onlineUserIds()).willReturn(setOf(1L))
        given(onlinePresenceService.activeUserIds(nn(any()))).willReturn(setOf(1L))
        given(userSettingsRepository.findByUserIdIn(nn(any())))
            .willReturn(listOf(settings(1, AudiencePolicy.FRIENDS)))

        val row = rowsFor(listOf(zoe)).single()

        assertThat(row.presence).isEqualTo(PlayerPresence.OFFLINE)
        assertThat(row.currentGameId).isNull()
    }

    @Test
    fun `a connected player who shares their presence reads online`() {
        given(onlinePresenceService.onlineUserIds()).willReturn(setOf(1L))
        given(onlinePresenceService.activeUserIds(nn(any()))).willReturn(setOf(1L))
        given(userSettingsRepository.findByUserIdIn(nn(any())))
            .willReturn(listOf(settings(1, AudiencePolicy.EVERYONE)))

        assertThat(rowsFor(listOf(zoe)).single().presence).isEqualTo(PlayerPresence.ONLINE)
    }

    @Test
    fun `connected but silent reads idle, not online`() {
        given(onlinePresenceService.onlineUserIds()).willReturn(setOf(1L))
        // Nothing has arrived from them inside the idle window.
        given(onlinePresenceService.activeUserIds(nn(any()))).willReturn(emptySet())
        given(userSettingsRepository.findByUserIdIn(nn(any())))
            .willReturn(listOf(settings(1, AudiencePolicy.EVERYONE)))

        assertThat(rowsFor(listOf(zoe)).single().presence).isEqualTo(PlayerPresence.IDLE)
    }

    @Test
    fun `money and form come off the read model`() {
        given(playerStatsReadRepository.findByUserIdIn(nn(any())))
            .willReturn(
                listOf(
                    PlayerStats(
                        userId = 1,
                        games = 3,
                        wins = 2,
                        draws = 0,
                        losses = 1,
                        winPct = 67,
                        totalWon = java.math.BigDecimal("184500.00"),
                        avgStake = java.math.BigDecimal("100.00"),
                        lastTrend = 12,
                        lastForm = "WLW",
                    ),
                ),
            )

        val row = rowsFor(listOf(zoe)).single()

        assertThat(row.earned).isEqualByComparingTo("184500.00")
        assertThat(row.avgStake).isEqualByComparingTo("100.00")
        assertThat(row.trend).isEqualTo(12)
        assertThat(row.streak).containsExactly("W", "L", "W")
        assertThat(row.winPct).isEqualTo(67)
    }

    @Test
    fun `a player with no read-model row is zeros rather than absent`() {
        val row = rowsFor(listOf(rook)).single()

        assertThat(row.earned).isEqualByComparingTo("0")
        assertThat(row.avgStake).isNull()
        assertThat(row.games).isZero()
        assertThat(row.streak).isEmpty()
    }

    // ---------------------------------------------------------------- fixtures

    /**
     * Mockito's `any()` hands back null, which Kotlin refuses for a non-null
     * parameter. Casting through here is the suite's existing workaround — see
     * `EarningsQueryServiceTest`.
     */
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /**
     * A matcher for the specification argument. `any()` returns null, and a
     * `Specification<User>` cast of null throws before Mockito ever sees it — so
     * register the matcher and hand back a real, empty specification.
     */
    private fun anySpec(): Specification<User> {
        any(Specification::class.java)

        return Specification { _, _, _ -> null }
    }

    private fun rowsFor(
        users: List<User>,
        viewerId: Long? = null,
        sorting: PlayerSorting = PlayerSorting(),
    ): List<com.playchess2earn.chess.player.dto.PlayerDto> {
        pagedUsers = users

        return service().getPlayers(viewerId, PageRequest.of(0, 12), filter(), sorting).page.content
    }

    /**
     * The quiet defaults — nobody connected, nothing played — so each test only
     * has to say what makes it different. Stubbed before the test body runs, so
     * a test's own `given` overrides rather than being overridden.
     */
    @BeforeEach
    fun stubEmptyWorld() {
        given(userRepository.findAll(anySpec(), nn(any(Pageable::class.java))))
            .willAnswer { invocation -> PageImpl(pagedUsers, invocation.getArgument(1), pagedUsers.size.toLong()) }
        given(gameRepository.findPlayingSeats(nn(any()))).willReturn(emptyList())
        given(onlinePresenceService.onlineUserIds()).willReturn(emptySet())
        given(onlinePresenceService.activeUserIds(nn(any()))).willReturn(emptySet())
        given(userSettingsRepository.findByUserIdIn(nn(any()))).willReturn(emptyList())
        given(playerStatsReadRepository.findByUserIdIn(nn(any()))).willReturn(emptyList())
        given(friendRepository.findAcceptedFriendIds(anyLong())).willReturn(emptyList())
    }

    private fun service(): PlayerService =
        PlayerService(
            userRepository,
            gameRepository,
            lobbyRepository,
            followRepository,
            friendRepository,
            userSettingsRepository,
            playerStatsRepository,
            playerStatsReadRepository,
            onlinePresenceService,
            PresenceProperties(),
            clock,
        )

    private var pagedUsers: List<User> = emptyList()

    private fun user(id: Long, nickname: String, rating: Int, title: String? = null) =
        User(
            id = id,
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
            rating = rating,
            title = title,
            enabled = true,
        )

    private fun seat(id: Long, board: String) =
        object : PlayingSeatRow {
            override val userId = id
            override val gameId = board
        }

    private fun settings(userId: Long, visibility: AudiencePolicy) =
        UserSettings(userId = userId, onlineVisibility = visibility)

    private fun filter() = PlayerFilter(
        ratingMin = null,
        ratingMax = null,
        country = null,
        search = null,
        playing = false,
        online = false,
        idle = false,
        titles = emptyList(),
        speeds = emptyList(),
        stakes = emptyList(),
        categoryVariant = null,
        categorySpeed = null,
    )
}
