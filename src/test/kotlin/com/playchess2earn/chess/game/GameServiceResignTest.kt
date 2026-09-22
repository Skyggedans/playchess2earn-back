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
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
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
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Optional
import java.util.stream.Stream

/**
 * A resignation is accepted on any board under way.
 *
 * The guard used to demand PROGRESS exactly, so a player with a draw offer on
 * the table, one who had asked for a takeback — a request its sender cannot
 * withdraw — or one whose takeback had just been granted was refused with
 * GAME_NOT_STARTED, the wrong name for a game both had been playing; and the
 * client's flag, which only asks that the first moves be made, sent a command
 * the server would not take. The offer falls with the resignation. A board
 * that has not left START is aborted, not resigned.
 */
class GameServiceResignTest {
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

    @BeforeEach
    fun stubInfrastructure() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(alice)
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("boardsUnderWay")
    @GameRule("GR-INTER-14")
    fun `a resignation over a standing offer ends the game and drops the offer`(board: Board) {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game(board.status, board.offerNickname)))

        resign()

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.RESIGN)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.RESIGNATION)
        assertThat(saved.concludedBy).isEqualTo("alice")
        assertThat(saved.winnerSide).isEqualTo(GameSide.BLACK)
        assertThat(saved.offerNickname).isNull()
    }

    @Test
    fun `a board that has not left START is aborted, not resigned`() {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game(GameStatus.START)))

        assertThatThrownBy { resign() }
            .isInstanceOfSatisfying(GameException::class.java) {
                assertThat(it.code).isEqualTo(StompErrorCode.GAME_NOT_STARTED)
            }
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `a finished board cannot be resigned`() {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game(GameStatus.DRAW)))

        assertThatThrownBy { resign() }
            .isInstanceOfSatisfying(GameException::class.java) {
                assertThat(it.code).isEqualTo(StompErrorCode.GAME_NOT_STARTED)
            }
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    private fun resign() {
        service.persistInteraction(
            authentication,
            GAME,
            StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.RESIGN),
        )
    }

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** A casual untimed board, alice white and bob black, in [status]. */
    private fun game(
        status: GameStatus,
        offerNickname: String? = null,
    ) = Game(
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
        status = status,
        offerNickname = offerNickname,
        whitePlayerNickname = "alice",
        blackPlayerNickname = "bob",
    )

    class Board(
        private val name: String,
        val status: GameStatus,
        val offerNickname: String?,
    ) {
        override fun toString() = name
    }

    companion object {
        private const val GAME = "g1"

        private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))

        @JvmStatic
        fun boardsUnderWay(): Stream<Arguments> =
            Stream.of(
                Arguments.of(Board("a board in progress", GameStatus.PROGRESS, null)),
                Arguments.of(Board("the opponent's draw offer standing", GameStatus.OFFER_DRAW, "bob")),
                Arguments.of(Board("my own draw offer standing", GameStatus.OFFER_DRAW, "alice")),
                Arguments.of(Board("my own takeback request standing", GameStatus.OFFER_REVERT_MOVE, "alice")),
                Arguments.of(Board("the opponent's takeback request standing", GameStatus.OFFER_REVERT_MOVE, "bob")),
                Arguments.of(Board("a takeback just granted", GameStatus.REVERT_MOVE, null)),
            )
    }
}
