package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Optional

/**
 * Declining a draw offer resumes the board it was made on — and nothing else.
 *
 * The decline used to carry a special case for a standing rematch offer that
 * rewrote the board's status to FINISH, whatever it had been: a stray DRAW/CANCEL
 * on a drawn board with a rematch pending turned "Draw" into "Checkmate" in the
 * record. A rematch offer is declined through its own interaction now.
 */
class GameServiceDrawOfferTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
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
            lichessMapper = object : LichessMapper() {},
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            fairPlayRefundRepository = mock(FairPlayRefundRepository::class.java),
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

    private val alice =
        mock(User::class.java).also {
            given(it.nickname).willReturn("alice")
        }

    private fun game(
        status: GameStatus,
        offerNickname: String? = null,
        rematchOffered: Boolean? = null,
    ) = Game(
        id = "g1",
        lobby =
            LobbyGame(
                id = "g1",
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.UNLIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = "alice",
                type = GameType.PUBLIC,
                creator = mock(User::class.java),
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.UNLIMITED,
        status = status,
        offerNickname = offerNickname,
        rematchOffered = rematchOffered,
        whitePlayerNickname = "alice",
        blackPlayerNickname = "bob",
    )

    private fun stub(game: Game) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(alice)
        given(gameRepository.findById("g1")).willReturn(Optional.of(game))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
    }

    private fun declineDraw() =
        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.CANCEL, interaction = GameInteraction.DRAW),
        )

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    @Test
    fun `declining a draw offer resumes play`() {
        stub(game(status = GameStatus.OFFER_DRAW, offerNickname = "bob"))

        declineDraw()

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.PROGRESS)
        assertThat(saved.offerNickname).isNull()
    }

    @Test
    @GameRule("GR-INTER-06")
    fun `a draw decline cannot touch a finished board`() {
        // A drawn board with a rematch offer standing: declining a draw here is
        // meaningless, and used to rewrite the ending to FINISH.
        stub(game(status = GameStatus.DRAW, offerNickname = "bob", rematchOffered = true))

        assertThatThrownBy { declineDraw() }
            .isInstanceOfSatisfying(GameException::class.java) {
                assertThat(it.code).isEqualTo(StompErrorCode.UNABLE_TO_CANCEL_GAME)
            }
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `a draw decline needs a draw offer to decline`() {
        stub(game(status = GameStatus.PROGRESS))

        assertThatThrownBy { declineDraw() }
            .isInstanceOfSatisfying(GameException::class.java) {
                assertThat(it.code).isEqualTo(StompErrorCode.UNABLE_TO_CANCEL_GAME)
            }
    }
}
