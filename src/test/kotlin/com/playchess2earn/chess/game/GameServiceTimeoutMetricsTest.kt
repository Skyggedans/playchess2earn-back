package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import java.math.BigDecimal
import java.time.Duration
import java.util.Optional

/**
 * The sweep tells the metric what it saw: whose clock ran out, how much was
 * on it when the deadline was armed, how long they had been silent, and
 * whether their session was still up — read before cleanUp() clears the
 * game's presence, recorded only once the timeout is saved.
 */
class GameServiceTimeoutMetricsTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameTimersCache = mock(Cache::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOps = mock(ValueOperations::class.java) as ValueOperations<String, Any>
    private val self = mock(GameService::class.java)
    private val registry = SimpleMeterRegistry()

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = gamePresenceService,
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            ratingService = mock(RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = mock(com.playchess2earn.chess.user.UserService::class.java),
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = self,
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = mock(ReputationPort::class.java),
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
            timeoutMetrics = GameTimeoutMetrics(registry, GameTimeoutProperties(frozenClock = Duration.ofSeconds(60))),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun count(kind: String) = registry.counter(GameTimeoutMetrics.METER, "kind", kind).count()

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    /** A casual board — nothing to settle — round 2, white to move, white's clock as given. */
    private fun game(
        whitePlayerTime: Int,
        status: GameStatus = GameStatus.PROGRESS,
    ): Game {
        val game =
            Game(
                id = "g1",
                lobby =
                    LobbyGame(
                        id = "g1",
                        bet = BigDecimal.ZERO,
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 180_000,
                        variant = GameVariant.CLASSIC,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "u1",
                        type = GameType.PUBLIC,
                        creator = user(1L),
                        whitePlayer = user(1L),
                        blackPlayer = user(2L),
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                currentRoundNumber = 2,
                currentSide = GameSide.WHITE,
                whitePlayerNickname = "u1",
                blackPlayerNickname = "u2",
                whitePlayerTime = whitePlayerTime,
                blackPlayerTime = 165_738,
            )

        // Black's move armed white's deadline; nothing has happened since.
        // White's ply before it is on the board too: the sweep reads the
        // clock from the saved game (EG-518), and no clock runs on one ply.
        return game.copy(
            allMoves =
                listOf(
                    GameMove(
                        gameId = "g1",
                        roundNumber = 2,
                        number = 17,
                        game = game,
                        fromSquare = "e1",
                        toSquare = "e2",
                        piece = 'K',
                        san = "Ke2",
                        uci = "e1e2",
                        side = GameSide.WHITE,
                        time = System.currentTimeMillis() - 160_000,
                        whitePlayerTime = whitePlayerTime,
                        blackPlayerTime = 165_738,
                    ),
                    GameMove(
                        gameId = "g1",
                        roundNumber = 2,
                        number = 18,
                        game = game,
                        fromSquare = "d5",
                        toSquare = "f3",
                        piece = 'Q',
                        san = "Qxf3+",
                        uci = "d5f3",
                        side = GameSide.BLACK,
                        time = System.currentTimeMillis() - 155_000,
                        whitePlayerTime = whitePlayerTime,
                        blackPlayerTime = 165_738,
                    ),
                ),
        )
    }

    /** White's deadline has expired, is still indexed, and this node claims it. */
    private fun stubExpiredDeadline(game: Game) {
        given(gameRepository.findById("g1")).willReturn(Optional.of(game))
        given(cacheManager.getCache(anyString())).willReturn(gameTimersCache)
        given(gameTimersCache.get(nn(any()), nn(eq(GameTimers::class.java))))
            .willReturn(GameTimers(GameSide.WHITE, System.currentTimeMillis() - 1_000))
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(redisTemplate.opsForValue()).willReturn(valueOps)
        given(valueOps.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(true)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java))))
            .willReturn(mock(StompGameShortDto::class.java))
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(emptyMap())
    }

    @Test
    fun `a connected player who let 154 seconds run out without a move is a frozen client`() {
        stubExpiredDeadline(game(whitePlayerTime = 154_000))

        service.checkGameTimers("g1")

        verify(self).saveGame(nn(any(Game::class.java)))
        assertThat(count(GameTimeoutMetrics.FROZEN)).isEqualTo(1.0)
        assertThat(count(GameTimeoutMetrics.CLOCK)).isZero()
    }

    @Test
    fun `a player in time trouble is a loss on the clock`() {
        stubExpiredDeadline(game(whitePlayerTime = 3_000))

        service.checkGameTimers("g1")

        assertThat(count(GameTimeoutMetrics.CLOCK)).isEqualTo(1.0)
        assertThat(count(GameTimeoutMetrics.FROZEN)).isZero()
    }

    @Test
    fun `a player the disconnect window was armed against is counted apart`() {
        stubExpiredDeadline(game(whitePlayerTime = 154_000))
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to System.currentTimeMillis() + 30_000))

        service.checkGameTimers("g1")

        assertThat(count(GameTimeoutMetrics.OFFLINE)).isEqualTo(1.0)
        assertThat(count(GameTimeoutMetrics.FROZEN)).isZero()
    }

    @Test
    fun `a game that ended before the claim counts nothing`() {
        stubExpiredDeadline(game(whitePlayerTime = 154_000, status = GameStatus.RESIGN))

        service.checkGameTimers("g1")

        assertThat(registry.find(GameTimeoutMetrics.METER).counters().map { it.count() }).containsOnly(0.0)
    }

    @Test
    fun `a timeout that could not be saved is not counted`() {
        // The claim's TTL lets the next tick retry; counting before the save
        // would count that retry twice.
        stubExpiredDeadline(game(whitePlayerTime = 154_000))
        given(self.saveGame(nn(any(Game::class.java)))).willThrow(IllegalStateException("db down"))

        assertThatThrownBy { service.checkGameTimers("g1") }.isInstanceOf(IllegalStateException::class.java)

        assertThat(count(GameTimeoutMetrics.FROZEN)).isZero()
    }
}
