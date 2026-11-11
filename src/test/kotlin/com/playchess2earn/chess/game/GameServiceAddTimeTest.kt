package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.redis.stubWindowCounter
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Optional

/**
 * The "+15 sec" gesture.
 *
 * Two things are worth pinning: the time always lands on the other player's
 * clock, and the running deadline moves by exactly what was granted rather than
 * being recomputed — recomputing would quietly hand back whatever the player on
 * move has already spent. The deadline is GameServiceClockTest's: it is armed
 * from the saved game once the gift commits (EG-518).
 */
class GameServiceAddTimeTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameTimersCache = mock(Cache::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOps = mock(ValueOperations::class.java) as ValueOperations<String, Any>
    private val self = mock(GameService::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = userService,
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = self,
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = mock(ReputationPort::class.java),
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    private fun <T> nn(value: T?): T = value as T

    private val authentication = mock(Authentication::class.java)

    /** White, and the one pressing the button in every test below. */
    private val alice =
        mock(User::class.java).also {
            given(it.nickname).willReturn("alice")
        }

    private fun lobby(
        timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
        bet: BigDecimal = BigDecimal.ZERO,
    ) = LobbyGame(
            id = "g1",
            // Free unless a test stakes it: a gift of time is a casual
            // board's gesture (GR-INTER-22).
            bet = bet,
            timeLimit = timeLimit,
            variant = GameVariant.CLASSIC,
            recordable = true,
            side = GameSideSelection.RANDOM,
            creatorNickname = "alice",
            type = GameType.PUBLIC,
            creator = mock(User::class.java),
        )

    private fun game(
        status: GameStatus = GameStatus.PROGRESS,
        timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
        bet: BigDecimal = BigDecimal.ZERO,
    ) = Game(
        id = "g1",
        lobby = lobby(timeLimit, bet),
        allMoves = emptyList(),
        timeLimit = timeLimit,
        status = status,
        whitePlayerNickname = "alice",
        blackPlayerNickname = "bob",
        whitePlayerTime = 300_000,
        blackPlayerTime = 200_000,
    )

    private fun stubInfrastructure(
        status: GameStatus = GameStatus.PROGRESS,
        timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
        runningSide: GameSide? = GameSide.BLACK,
        used: Long = 1L,
        bet: BigDecimal = BigDecimal.ZERO,
    ) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(alice)
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(status, timeLimit, bet)))
        given(cacheManager.getCache(anyString())).willReturn(gameTimersCache)
        given(gameTimersCache.get(nn(any()), nn(eq(GameTimers::class.java))))
            .willReturn(runningSide?.let { GameTimers(it, DEADLINE) })
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(redisTemplate.opsForValue()).willReturn(valueOps)
        stubWindowCounter(redisTemplate) { used }
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
    }

    private fun <T> eq(value: T): T = org.mockito.ArgumentMatchers.eq(value)

    private fun addTime() =
        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.ADD_TIME),
        )

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    @Test
    @GameRule("GR-CLOCK-03")
    fun `credits the opponent's clock and never your own`() {
        stubInfrastructure()

        addTime()

        val saved = savedGame()
        assertThat(saved.blackPlayerTime).isEqualTo(215_000)
        assertThat(saved.whitePlayerTime).isEqualTo(300_000)
    }

    @Test
    @GameRule("GR-INTER-22")
    fun `a board with money on it takes no gift of time and no takeback`() {
        // Either one changes what a staked game is worth to the two who put
        // money on it, and each is a lever to lean on an opponent with. The
        // refusal is the server's: a client that still shows the button is
        // told no before anything is written.
        stubInfrastructure(bet = BigDecimal("10"))

        assertThatThrownBy { addTime() }
            .isInstanceOf(GameException::class.java)
            .hasMessageContaining("staked")

        assertThatThrownBy {
            service.persistInteraction(
                authentication,
                "g1",
                StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.REVERT_MOVE),
            )
        }.isInstanceOf(GameException::class.java)
            .hasMessageContaining("staked")

        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `refuses on a game with no clock`() {
        stubInfrastructure(timeLimit = GameTimeLimit.UNLIMITED)

        assertThatThrownBy { addTime() }
            .isInstanceOf(GameException::class.java)
            .hasMessageContaining("no running clock")
    }

    @Test
    fun `refuses once the game is over`() {
        stubInfrastructure(status = GameStatus.RESIGN)

        assertThatThrownBy { addTime() }.isInstanceOf(GameException::class.java)
    }

    @Test
    fun `stops after the fifth gift`() {
        stubInfrastructure(used = 6L)

        addTime()

        // Silently a no-op rather than an error: the button did nothing, and the
        // player who pressed it is not the one being protected from.
        val saved = savedGame()
        assertThat(saved.blackPlayerTime).isEqualTo(200_000)
        verify(zSet, never()).incrementScore(anyString(), nn(any()), anyDouble())
    }

    @Test
    fun `still gives the time when redis cannot count`() {
        stubInfrastructure()
        stubWindowCounter(redisTemplate) { throw RuntimeException("redis down") }

        addTime()

        // Failing closed would break a working button; failing open costs an
        // opponent some extra seconds.
        assertThat(savedGame().blackPlayerTime).isEqualTo(215_000)
    }

    @Test
    fun `never routes through the offer machinery`() {
        // ADD_TIME pairs with no status, and getStatus throws on a pair it does
        // not know — so a future refactor that sent it through processOffer would
        // fail at runtime rather than at compile time. This is the guard.
        assertThatThrownBy {
            GameStatus.getStatus(GameAction.OFFER, GameInteraction.ADD_TIME)
        }.isInstanceOf(IllegalArgumentException::class.java)

        stubInfrastructure()

        addTime()

        assertThat(savedGame().status).isEqualTo(GameStatus.PROGRESS)
    }

    private companion object {
        const val DEADLINE = 1_700_000_000_000L
    }
}
