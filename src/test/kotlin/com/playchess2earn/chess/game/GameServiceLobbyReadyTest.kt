package com.playchess2earn.chess.game

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.copy
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.LobbyGameReadyToStartEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.slf4j.LoggerFactory
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import java.math.BigDecimal
import java.util.Optional

/**
 * The game a lobby starts is created once, however many times the event that
 * starts it is delivered.
 *
 * Spring Modulith republishes outstanding events on restart, and a
 * `LobbyGameReadyToStartEvent` whose listener had committed but was not yet
 * marked complete comes round again. Creating the game a second time failed on
 * `games_pkey` inside the listener's transaction — on every restart, until
 * somebody completed the event by hand (EG-460).
 *
 * And only while the lobby still waits for it (EG-510, the owner's decision of
 * 2026-10-09): an event resubmitted minutes later, for a lobby whose game was
 * made or that is no longer accepted, or gone, completes with no effect and a
 * WARN, rather than starting a game or failing on every resubmission.
 */
class GameServiceLobbyReadyTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val lichessMapper = mock(LichessMapper::class.java)
    private val runningGamesService = mock(RunningGamesService::class.java)
    private val self = mock(GameService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = lichessMapper,
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(com.playchess2earn.chess.money.MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = runningGamesService,
            userService = mock(com.playchess2earn.chess.user.UserService::class.java),
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = self,
            lobbyRepository = lobbyRepository,
            reputationPort = mock(ReputationPort::class.java),
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(GameService::class.java) as Logger

    @BeforeEach
    fun setUp() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
    }

    private fun warnings() = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    private val white = User(id = 1L, email = "u1@example.com", nickname = "u1", roles = listOf(UserRole.USER))
    private val black = User(id = 2L, email = "u2@example.com", nickname = "u2", roles = listOf(UserRole.USER))

    private fun lobby() =
        LobbyGame(
            id = "g1",
            bet = BigDecimal("10"),
            timeLimit = GameTimeLimit.LIMITED,
            time = 180_000,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.RANDOM,
            creatorNickname = "u1",
            type = GameType.PUBLIC,
            creator = white,
            whitePlayer = white,
            blackPlayer = black,
            status = LobbyGameStatus.ACCEPTED,
        )

    @Test
    fun `a second ready event for a lobby whose game exists is a no-op`() {
        given(gameRepository.existsById("g1")).willReturn(true)

        service.onLobbyGameReadyToStart(LobbyGameReadyToStartEvent("g1"))

        verify(lobbyRepository, never()).findById(anyString())
        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(runningGamesService)
        assertThat(warnings()).singleElement().asString().contains("g1")
    }

    @ParameterizedTest
    @GameRule("GR-PRES-15")
    @EnumSource(LobbyGameStatus::class, names = ["WAIT", "CANCELED"])
    fun `a ready event for a lobby that is not accepted creates nothing, with a WARN`(status: LobbyGameStatus) {
        given(gameRepository.existsById("g1")).willReturn(false)
        given(lobbyRepository.findById("g1")).willReturn(Optional.of(lobby().copy(status = status)))
        // Everything a game needs to be made, so that only the lobby's status can stop it.
        given(lichessMapper.mapToLichessVariant(GameVariant.CLASSIC)).willReturn("standard")
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        service.onLobbyGameReadyToStart(LobbyGameReadyToStartEvent("g1"))

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(runningGamesService)
        assertThat(warnings()).singleElement().asString().contains("g1", status.name)
    }

    @Test
    fun `a ready event for a lobby that is gone creates nothing and completes, with a WARN`() {
        given(gameRepository.existsById("g1")).willReturn(false)
        given(lobbyRepository.findById("g1")).willReturn(Optional.empty())

        assertThatCode { service.onLobbyGameReadyToStart(LobbyGameReadyToStartEvent("g1")) }.doesNotThrowAnyException()

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(runningGamesService)
        assertThat(warnings()).singleElement().asString().contains("g1")
    }

    @Test
    fun `the first ready event creates the game`() {
        given(gameRepository.existsById("g1")).willReturn(false)
        given(lobbyRepository.findById("g1")).willReturn(Optional.of(lobby()))
        given(lichessMapper.mapToLichessVariant(GameVariant.CLASSIC)).willReturn("standard")
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        service.onLobbyGameReadyToStart(LobbyGameReadyToStartEvent("g1"))

        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self).saveGame(nn(saved.capture()))
        // The row takes its id from the lobby when it is persisted.
        assertThat(saved.value.lobby.id).isEqualTo("g1")
        assertThat(saved.value.status).isEqualTo(GameStatus.START)
    }
}
