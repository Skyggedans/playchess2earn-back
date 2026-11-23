package com.playchess2earn.chess.player

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.follow.FollowRepository
import com.playchess2earn.chess.friend.FriendRepository
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.PresenceProperties
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.copy
import com.playchess2earn.chess.user.UserRepository
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal

/**
 * The players header's counts against the list the Online filter shows (EG-802).
 *
 * On the stand the header said "2 online" over an Online filter that listed
 * nobody: the count was every live socket — idle players, players hiding their
 * presence, the viewer — while the filter was strictly the active, visible
 * ones. Both now mean "on the site and not at a board, as this viewer may see
 * it". The count first left the viewer out, so a lone viewer read "0 online"
 * over a list holding themself; it is now the list's own size, viewer
 * included. Run against Postgres because the count is the filter's own query,
 * and only a real one proves they agree.
 */
class PlayersStatsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var lobbies: LobbyRepository

    @Autowired private lateinit var settings: UserSettingsRepository

    @Autowired private lateinit var statsRepository: PlayerStatsRepository

    @Autowired private lateinit var statsReadRepository: PlayerStatsReadRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val friends = mock(FriendRepository::class.java)
    private val presence = mock(OnlinePresenceService::class.java)

    private lateinit var me: User
    private lateinit var active: User
    private lateinit var idle: User
    private lateinit var hidden: User
    private lateinit var playing: User
    private lateinit var opponent: User
    private lateinit var closed: User

    @BeforeEach
    fun setUp() {
        me = users.save(catalogUser("me"))
        active = users.save(catalogUser("active_ann"))
        idle = users.save(catalogUser("idle_ida"))
        // No settings row: onlineVisibility defaults to FRIENDS.
        hidden = users.save(catalogUser("hidden_hal"))
        playing = users.save(catalogUser("playing_pat"))
        opponent = users.save(catalogUser("offline_otto"))
        closed = users.save(catalogUser("closed_cleo").copy(enabled = false))

        listOf(me, active, idle, playing, closed).forEach {
            settings.save(UserSettings(userId = it.id!!, onlineVisibility = AudiencePolicy.EVERYONE))
        }

        board("live1", playing, opponent, GameStatus.PROGRESS)

        given(presence.onlineUserIds())
            .willReturn(setOf(me.id!!, active.id!!, idle.id!!, hidden.id!!, playing.id!!, closed.id!!))
        // Idle Ida has sent nothing inside the idle window.
        given(presence.activeUserIds(nn(any())))
            .willReturn(setOf(me.id!!, active.id!!, hidden.id!!, playing.id!!, closed.id!!))
        given(friends.findAcceptedFriendIds(anyLong())).willReturn(emptyList())
    }

    @Test
    fun `the Online filter lists the active and the idle players on the site, and nobody at a board or hidden`() {
        assertThat(onlineList(viewerId = null))
            .containsExactlyInAnyOrder("me", "active_ann", "idle_ida")
    }

    @Test
    fun `the online count is exactly what the Online filter lists for an anonymous visitor`() {
        assertThat(service().getStats(null).online).isEqualTo(onlineList(viewerId = null).size).isEqualTo(3)
    }

    @Test
    fun `the online count is exactly what the Online filter lists for a signed-in viewer, the viewer included`() {
        assertThat(onlineList(viewerId = me.id)).contains("me")
        assertThat(service().getStats(me.id).online).isEqualTo(onlineList(viewerId = me.id).size).isEqualTo(3)
    }

    @Test
    fun `a viewer alone on the site counts one online, themself, as the Online filter lists them`() {
        given(presence.onlineUserIds()).willReturn(setOf(me.id!!))
        given(presence.activeUserIds(nn(any()))).willReturn(setOf(me.id!!))

        assertThat(onlineList(viewerId = me.id)).containsExactly("me")
        assertThat(service().getStats(me.id).online).isEqualTo(1)
    }

    @Test
    fun `a friends-only player is counted for their friend and for nobody else`() {
        given(friends.findAcceptedFriendIds(me.id!!)).willReturn(listOf(hidden.id!!))

        assertThat(service().getStats(me.id).online).isEqualTo(onlineList(viewerId = me.id).size).isEqualTo(4)
        assertThat(service().getStats(null).online).isEqualTo(3)
        assertThat(onlineList(viewerId = me.id)).contains("hidden_hal")
        assertThat(onlineList(viewerId = null)).doesNotContain("hidden_hal")
    }

    @Test
    fun `games playing counts the boards in progress and not the finished ones`() {
        board("live2", active, idle, GameStatus.OFFER_DRAW)
        board("done1", active, idle, GameStatus.RESIGN)

        assertThat(service().getStats(null).gamesPlaying).isEqualTo(2)
    }

    @Test
    fun `lobby open counts the public games waiting for an opponent and nothing else`() {
        lobby("wait1", GameType.PUBLIC, LobbyGameStatus.WAIT)
        lobby("wait2", GameType.PUBLIC, LobbyGameStatus.WAIT)
        lobby("gone1", GameType.PUBLIC, LobbyGameStatus.CANCELED)
        lobby("chal1", GameType.CHALLENGE, LobbyGameStatus.WAIT)

        assertThat(service().getStats(null).lobbyOpen).isEqualTo(2)
    }

    private fun onlineList(viewerId: Long?): List<String> =
        service()
            .getPlayers(viewerId, PageRequest.of(0, 50), onlineFilter())
            .page
            .content
            .map { it.nickname }

    private fun service(): PlayerService =
        PlayerService(
            users,
            games,
            lobbies,
            mock(FollowRepository::class.java),
            friends,
            settings,
            statsRepository,
            statsReadRepository,
            presence,
            PresenceProperties(),
        )

    private fun lobby(
        id: String,
        type: GameType,
        status: LobbyGameStatus,
    ) {
        entityManager.persist(lobbyGame(id, active, null, type, status))
        entityManager.flush()
    }

    private fun board(
        id: String,
        white: User,
        black: User,
        status: GameStatus,
    ) {
        val lobby = lobbyGame(id, white, black, GameType.PUBLIC, LobbyGameStatus.ACCEPTED)

        entityManager.persist(lobby)
        entityManager.persist(
            Game(
                id = id,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
            ),
        )
        entityManager.flush()
    }

    private fun lobbyGame(
        id: String,
        white: User,
        black: User?,
        type: GameType,
        status: LobbyGameStatus,
    ) = LobbyGame(
        id = id,
        bet = BigDecimal.ZERO,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        whitePlayer = white,
        blackPlayer = black,
        status = status,
        creatorNickname = white.nickname,
        type = type,
        creator = white,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun onlineFilter() =
        PlayerFilter(
            ratingMin = null,
            ratingMax = null,
            country = null,
            search = null,
            playing = false,
            online = true,
            idle = false,
            titles = emptyList(),
            speeds = emptyList(),
            stakes = emptyList(),
            categoryVariant = null,
            categorySpeed = null,
        )
}
