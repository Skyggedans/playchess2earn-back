package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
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
import java.math.BigDecimal
import java.time.Duration
import java.util.Optional

/**
 * A clock deadline that outlived its game.
 *
 * cleanUp drops the deadline when a round ends, but if Redis misses that beat
 * the entry stays indexed with its payload. The sweep then claimed the game
 * every tick, saw it finished and returned — leaving the entry in place. The
 * moment a rematch put the game back in progress, round 1's deadline timed
 * round 2 out before anyone had moved.
 */
class GameServiceStaleDeadlineTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameTimersCache = mock(Cache::class.java)
    private val gameRepository = mock(GameRepository::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOps = mock(ValueOperations::class.java) as ValueOperations<String, Any>
    private val self = mock(GameService::class.java)
    private val gameMapper = mock(GameMapper::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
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
            userService = mock(UserService::class.java),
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

    private fun game(status: GameStatus) =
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
                    creatorNickname = "alice",
                    type = GameType.PUBLIC,
                    creator = mock(User::class.java),
                ),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = status,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
        )

    /** 1.e4 e5 on a live board, white to move with 5 s from black's reply 6 s ago. */
    private fun outOfTime(): Game {
        val board = game(GameStatus.PROGRESS).copy(currentSide = GameSide.WHITE, whitePlayerTime = 5_000)
        val repliedAt = System.currentTimeMillis() - 6_000

        return board.copy(
            allMoves =
                listOf("e2" to "e4", "e7" to "e5").mapIndexed { index, (from, to) ->
                    GameMove(
                        gameId = "g1",
                        roundNumber = 1,
                        number = index + 1,
                        game = board,
                        fromSquare = from,
                        toSquare = to,
                        piece = 'P',
                        san = to,
                        uci = from + to,
                        side = if (index == 0) GameSide.WHITE else GameSide.BLACK,
                        time = repliedAt - (1 - index) * 5_000L,
                        whitePlayerTime = 5_000,
                        blackPlayerTime = 180_000,
                    )
                },
        )
    }

    /** An expired deadline for white, still indexed and claimable. */
    private fun stubExpiredDeadline(status: GameStatus) {
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(status)))
        given(cacheManager.getCache(anyString())).willReturn(gameTimersCache)
        given(gameTimersCache.get(nn(any()), nn(eq(GameTimers::class.java))))
            .willReturn(GameTimers(GameSide.WHITE, System.currentTimeMillis() - 1_000))
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(redisTemplate.opsForValue()).willReturn(valueOps)
        given(valueOps.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(true)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java))))
            .willReturn(mock(StompGameShortDto::class.java))
    }

    @Test
    @GameRule("GR-CLOCK-04")
    fun `a deadline that outlived its game is dropped, not kept for the next round`() {
        stubExpiredDeadline(GameStatus.DRAW)

        service.checkGameTimers("g1")

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(zSet).remove(GameService.TIMER_DEADLINES, "g1")
        verify(gameTimersCache).evict("g1")
    }

    @Test
    @GameRule("GR-CLOCK-06")
    fun `a deadline on a board whose clock has not started settles nothing and is dropped`() {
        // No clock runs until both sides have moved (GR-CLOCK-01), so a deadline
        // on a START board is left over from the last round: a move writes its
        // timer after its own commit, and a resignation committed in between
        // leaves that timer alive on the finished board. A rematch puts the
        // board back at START — in progress — and the old deadline would time
        // the new round out before anyone had moved, paying out its stakes.
        stubExpiredDeadline(GameStatus.START)

        service.checkGameTimers("g1")

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(zSet).remove(GameService.TIMER_DEADLINES, "g1")
        verify(gameTimersCache).evict("g1")
    }

    @Test
    fun `a live game past its deadline is timed out`() {
        stubExpiredDeadline(GameStatus.PROGRESS)
        // Out of time by the saved game too (EG-518): white had 5 s from
        // black's reply 6 s ago.
        given(gameRepository.findById("g1")).willReturn(Optional.of(outOfTime()))

        service.checkGameTimers("g1")

        verify(self).saveGame(nn(any(Game::class.java)))
    }
}
