package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.EvaluatePositionEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.scalachesswrapper.LichessGame
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import java.math.BigDecimal

/**
 * A game with a bot in it (EG-882) is played like any other, but two things a
 * game sets off are not for it: the live engine evaluation — no engine runs
 * during live play, and the showcase must not double the engine's load — and
 * the trophies, which a human could otherwise farm off `bot_rookie`.
 */
class GameServiceBotGameTest {
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val trophyPort = mock(TrophyPort::class.java)
    private val self = mock(GameService::class.java)

    private val cacheManager =
        mock(CacheManager::class.java).also { given(it.getCache(anyString())).willReturn(mock(Cache::class.java)) }

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val gameRepository =
        mock(GameRepository::class.java).also {
            given(it.findSeriesScore(anyString())).willReturn(SeriesScoreCounters(0, 0))
        }

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(com.playchess2earn.chess.money.MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = mock(com.playchess2earn.chess.user.UserService::class.java),
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = self,
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = mock(ReputationPort::class.java),
            referralPort = mock(ReferralPort::class.java),
            trophyPort = trophyPort,
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    private val zoe = User(id = 1L, email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER))
    private val rook = User(id = 2L, email = "rook@example.com", nickname = "rook", roles = listOf(UserRole.USER))
    private val knight =
        User(id = 3L, email = "bot_knight@bots.invalid", nickname = "bot_knight", roles = listOf(UserRole.USER, UserRole.BOT))

    @Test
    fun `a move in a bot game asks the engine for no live evaluation`() {
        moveIn(board(zoe, knight))

        verify(eventPublisher, never()).publishEvent(nn(any(EvaluatePositionEvent::class.java)))
    }

    @Test
    fun `a move between people still asks for its live evaluation`() {
        moveIn(board(zoe, rook))

        verify(eventPublisher).publishEvent(nn(any(EvaluatePositionEvent::class.java)))
    }

    @Test
    fun `a finished bot game credits no trophy`() {
        given(gameMapper.mapToStompDto(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service.saveGame(board(knight, zoe, status = GameStatus.RESIGN))

        verify(trophyPort, never()).recordGameFinished(org.mockito.ArgumentMatchers.anyLong())
    }

    @Test
    fun `a finished game between people credits both players`() {
        given(gameMapper.mapToStompDto(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service.saveGame(board(zoe, rook, status = GameStatus.RESIGN))

        verify(trophyPort).recordGameFinished(1L)
        verify(trophyPort).recordGameFinished(2L)
    }

    private fun moveIn(game: Game) {
        val frame = StompGameDto(id = GAME, status = GameStatus.PROGRESS)

        given(self.persistMoveAs(nn(any()), anyString(), nn(any())))
            .willReturn(
                GameService.MoveOutcome(
                    updatedGame = game,
                    gameDto = frame,
                    lichessGame = LichessGame.create("standard", listOf("e4", "e5")),
                    nextMoveSide = GameSide.WHITE,
                ),
            )
        given(gameMapper.mapToStompShortDto(frame)).willReturn(StompGameShortDto(id = GAME))

        service.moveAs(zoe, GAME, StompGameMoveDto(fromSquare = "e7", toSquare = "e5", uci = "e7e5", time = 0L, number = 2))
    }

    private fun board(
        white: User,
        black: User,
        status: GameStatus = GameStatus.PROGRESS,
    ) = Game(
        id = GAME,
        lobby =
            LobbyGame(
                id = GAME,
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.LIMITED,
                time = 300_000,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.WHITE,
                creatorNickname = white.nickname,
                type = GameType.CHALLENGE,
                creator = white,
                whitePlayer = white,
                blackPlayer = black,
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = status,
        fen = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2",
        whitePlayerNickname = white.nickname,
        blackPlayerNickname = black.nickname,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val GAME = "g1"
    }
}
