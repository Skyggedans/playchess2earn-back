package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.user.User
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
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
import org.springframework.data.redis.core.ZSetOperations
import java.math.BigDecimal
import java.util.Optional

class GameServiceAbandonTest {

    private val cacheManager = mock(CacheManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)

    private val service = GameService(
        cacheManager = cacheManager,
        entityManager = mock(EntityManager::class.java),
        gameMapper = gameMapper,
        gameMoveMapper = mock(GameMoveMapper::class.java),
        gameRepository = gameRepository,
        gameRoundRepository = mock(GameRoundRepository::class.java),
        lichessMapper = mock(LichessMapper::class.java),
        eventPublisher = eventPublisher,
        lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
        moneyService = moneyService,
        ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
        redisTemplate = redisTemplate,
        runningGamesService = mock(RunningGamesService::class.java),
        userService = mock(com.playchess2earn.chess.user.UserService::class.java),
        lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
        self = self,
        lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
    )

    private fun <T> nn(value: T?): T = value as T

    private fun lobby() = LobbyGame(
        id = "g1",
        bet = BigDecimal.ZERO,
        timeLimit = GameTimeLimit.UNLIMITED,
        variant = GameVariant.CLASSIC,
        recordable = true,
        side = GameSideSelection.RANDOM,
        creatorNickname = "alice",
        type = GameType.PUBLIC,
        creator = mock(User::class.java),
    )

    private fun game(status: GameStatus) = Game(
        id = "g1",
        lobby = lobby(),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.UNLIMITED,
        status = status,
    )

    @Test
    fun abandonsAnInProgressGameAsCancelWithoutCommission() {
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(GameStatus.PROGRESS)))
        // cleanUp() touches these caches / redis — stub so the !! and calls don't NPE.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        val outcome = service.abandonStaleGame("g1")

        assertThat(outcome).isEqualTo(AbandonOutcome.ABANDONED)

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(GameStatus.CANCEL)
        verify(moneyService, never()).takeCommission(nn(any(User::class.java)))
    }

    @Test
    fun skipsAnAlreadyTerminalGame() {
        val terminal = mock(Game::class.java)
        given(terminal.status).willReturn(GameStatus.DRAW)
        given(gameRepository.findById("g1")).willReturn(Optional.of(terminal))

        val outcome = service.abandonStaleGame("g1")

        assertThat(outcome).isEqualTo(AbandonOutcome.SKIPPED)
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }
}
