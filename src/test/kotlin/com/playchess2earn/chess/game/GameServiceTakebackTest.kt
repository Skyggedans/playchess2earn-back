package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Optional

/**
 * A granted takeback rewinds the record, not only the board.
 *
 * The row's SAN list is what rebuilds the board once the cache is cold (a
 * correspondence board a day later, a Redis restart). The takeback used to
 * rewind the position, the clocks and the move rows and leave the SAN list
 * one ply ahead — so the rebuilt board put the wrong side on move, and with
 * the turn guard that side was then refused NOT_YOUR_TURN for good.
 */
class GameServiceTakebackTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            fairPlayRefundRepository = mock(FairPlayRefundRepository::class.java),
            ratingService = mock(RatingService::class.java),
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

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))

    @BeforeEach
    fun stubInfrastructure() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(alice)
        // An empty board cache: the position is rebuilt from the game's SAN list.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
    }

    @Test
    @GameRule("GR-FRAME-09")
    fun `a granted takeback rewinds the record as well as the board`() {
        // After 1.e4 e5 bob asks for his move back and alice grants it.
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(listOf(e4, e5))))

        grant()

        val saved = savedGame()
        assertThat(saved.moves).hasSize(1)
        assertThat(saved.sans).isEqualTo("e4")
        assertThat(saved.currentSide).isEqualTo(GameSide.BLACK)
        assertThat(saved.status).isEqualTo(GameStatus.REVERT_MOVE)
    }

    @Test
    fun `taking back the only move leaves no record at all`() {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(listOf(e4))))

        grant()

        val saved = savedGame()
        assertThat(saved.moves).isEmpty()
        assertThat(saved.sans).isNull()
    }

    private fun grant() {
        service.persistInteraction(
            authentication,
            GAME,
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.REVERT_MOVE),
        )
    }

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private data class Ply(
        val from: String,
        val to: String,
        val piece: Char,
        val san: String,
    )

    private val e4 = Ply("e2", "e4", 'P', "e4")
    private val e5 = Ply("e7", "e5", 'P', "e5")

    /** Bob's takeback request stands over an untimed board with [plies] played; alice is white. */
    private fun board(plies: List<Ply>): Game {
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal.ZERO,
                        timeLimit = GameTimeLimit.UNLIMITED,
                        time = 300_000,
                        variant = GameVariant.CLASSIC,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = alice,
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.UNLIMITED,
                status = GameStatus.OFFER_REVERT_MOVE,
                offerNickname = "bob",
                sans = plies.joinToString(" ") { it.san },
                halfMoves = plies.size,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
            )

        return game.copy(
            allMoves =
                plies.mapIndexed { index, ply ->
                    GameMove(
                        gameId = GAME,
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = ply.from,
                        toSquare = ply.to,
                        piece = ply.piece,
                        san = ply.san,
                        uci = ply.from + ply.to,
                        side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                        time = 0L,
                        whitePlayerTime = 0,
                        blackPlayerTime = 0,
                    )
                },
        )
    }

    companion object {
        private const val GAME = "g1"
    }
}
