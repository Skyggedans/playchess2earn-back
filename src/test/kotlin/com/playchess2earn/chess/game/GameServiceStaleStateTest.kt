package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.web.StompErrorCode
import jakarta.persistence.EntityManager
import jakarta.persistence.OptimisticLockException
import jakarta.persistence.PersistenceException
import jakarta.persistence.PessimisticLockException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.CannotAcquireLockException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.security.core.Authentication
import java.sql.SQLException

/**
 * A command that lost an optimistic-lock race on the game row.
 *
 * Game carries @Version: a move or interaction computed from a board another
 * write has since replaced (the opponent, a timer sweep, the other replica)
 * fails at saveGame instead of overwriting the newer row. That failure used to
 * be a bare exception nothing handled — Spring logged "Unhandled exception from
 * message handler method" and the player got neither an error frame nor the
 * state they were missing. It is now a refusal like any other: a named error on
 * the game's error topic, and the current frame republished so the client
 * resyncs.
 */
class GameServiceStaleStateTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val cacheManager =
        mock(CacheManager::class.java).also {
            given(it.getCache(anyString())).willReturn(mock(Cache::class.java))
        }

    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = mock(GameRepository::class.java),
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(com.playchess2earn.chess.money.MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            fairPlayRefundRepository = mock(com.playchess2earn.chess.money.FairPlayRefundRepository::class.java),
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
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
        )

    private val move = StompGameMoveDto(fromSquare = "e2", toSquare = "e4", uci = "e2e4", time = 1L, number = 1)
    private val resign = StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.RESIGN)

    /**
     * What the client is told to read instead: the committed frame, from
     * games_cache. A real frame, mid-round: the republish names the round's
     * start (none recorded here), which a mock's `copy` could not.
     */
    private val currentFrame =
        StompGameDto(id = "g1", fen = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2", halfMoves = 2, currentRoundNumber = 1)

    @Test
    @GameRule("GR-INTER-01")
    fun `a move that lost the race is refused as stale and the current frame is republished`() {
        given(self.persistMove(nn(any()), anyString(), nn(any()))).willThrow(OptimisticLockException("games row moved"))
        given(self.getGame("g1")).willReturn(currentFrame)

        assertThatThrownBy { service.move(authentication, "g1", move) }
            .isInstanceOf(GameException::class.java)
            .extracting("code")
            .isEqualTo(StompErrorCode.GAME_STATE_STALE)

        assertThat(publishedTo("/topic/game/g1")).contains(currentFrame)
    }

    @Test
    fun `an interaction that lost the race is refused the same way`() {
        given(self.persistInteraction(nn(any()), anyString(), nn(any()))).willThrow(OptimisticLockException("games row moved"))
        given(self.getGame("g1")).willReturn(currentFrame)

        assertThatThrownBy { service.processInteraction(authentication, "g1", resign) }
            .isInstanceOf(GameException::class.java)
            .extracting("code")
            .isEqualTo(StompErrorCode.GAME_STATE_STALE)

        assertThat(publishedTo("/topic/game/g1")).contains(currentFrame)
    }

    @Test
    fun `a balance row that lost the race in the same transaction is the same refusal`() {
        // user_balances carries @Version too and is written by settleRating inside the
        // move's transaction; its conflict arrives Spring-translated, not as jakarta's.
        given(self.persistMove(nn(any()), anyString(), nn(any())))
            .willThrow(ObjectOptimisticLockingFailureException("UserBalance", 7L))
        given(self.getGame("g1")).willReturn(currentFrame)

        assertThatThrownBy { service.move(authentication, "g1", move) }
            .isInstanceOf(GameException::class.java)
            .extracting("code")
            .isEqualTo(StompErrorCode.GAME_STATE_STALE)
    }

    @Test
    fun `a deadlock on the balances is refused as stale, not lost`() {
        // A staked rematch escrows two balances in one transaction; another
        // transaction over the same pair (a second board between the same two
        // players) can deadlock it. Postgres picks a loser, Spring translates it
        // to a pessimistic-locking failure — which is as stale as a version clash.
        given(self.persistInteraction(nn(any()), anyString(), nn(any())))
            .willThrow(CannotAcquireLockException("deadlock detected"))
        given(self.getGame("g1")).willReturn(currentFrame)

        assertThatThrownBy { service.processInteraction(authentication, "g1", resign) }
            .isInstanceOf(GameException::class.java)
            .extracting("code")
            .isEqualTo(StompErrorCode.GAME_STATE_STALE)
    }

    @Test
    fun `the same deadlock seen through the entity manager is the same refusal`() {
        given(self.persistInteraction(nn(any()), anyString(), nn(any())))
            .willThrow(PessimisticLockException("deadlock detected"))
        given(self.getGame("g1")).willReturn(currentFrame)

        assertThatThrownBy { service.processInteraction(authentication, "g1", resign) }
            .isInstanceOf(GameException::class.java)
            .extracting("code")
            .isEqualTo(StompErrorCode.GAME_STATE_STALE)
    }

    @Test
    fun `a move whose row collided with a concurrent one is refused as stale`() {
        // Two deliveries of one move in flight: both compute the same (game,
        // round, number) for their row, and the one that inserts second hits the
        // moves primary key before the games row's version is ever compared. The
        // flush is the EntityManager's own, so it arrives as Hibernate's exception
        // under a PersistenceException — GameMoveKeyRepositoryTest pins the shape.
        given(self.persistMove(nn(any()), anyString(), nn(any()))).willThrow(collidingMoveRow())
        given(self.getGame("g1")).willReturn(currentFrame)

        assertThatThrownBy { service.move(authentication, "g1", move) }
            .isInstanceOf(GameException::class.java)
            .extracting("code")
            .isEqualTo(StompErrorCode.GAME_STATE_STALE)

        assertThat(publishedTo("/topic/game/g1")).contains(currentFrame)
    }

    @Test
    fun `the same collision seen through a repository proxy is the same refusal`() {
        given(self.persistMove(nn(any()), anyString(), nn(any())))
            .willThrow(DataIntegrityViolationException("could not execute statement", collidingMoveRow().cause))
        given(self.getGame("g1")).willReturn(currentFrame)

        assertThatThrownBy { service.move(authentication, "g1", move) }
            .isInstanceOf(GameException::class.java)
            .extracting("code")
            .isEqualTo(StompErrorCode.GAME_STATE_STALE)
    }

    @Test
    fun `a constraint that is not the move row's still propagates untouched`() {
        // A settlement or round row failing a constraint is a bug, not a lost
        // race; telling the player "the game changed, resend" would hide it.
        val elsewhere =
            PersistenceException(
                ConstraintViolationException("could not execute statement", SQLException("duplicate key"), "user_balances_user_id_key"),
            )

        given(self.persistMove(nn(any()), anyString(), nn(any()))).willThrow(elsewhere)

        assertThatThrownBy { service.move(authentication, "g1", move) }.isSameAs(elsewhere)
    }

    private fun collidingMoveRow() =
        PersistenceException(
            ConstraintViolationException(
                "could not execute statement",
                SQLException("duplicate key value violates unique constraint \"moves_pkey\""),
                "moves_pkey",
            ),
        )

    @Test
    fun `any other failure still propagates untouched`() {
        given(self.persistMove(nn(any()), anyString(), nn(any()))).willThrow(IllegalStateException("something else"))

        assertThatThrownBy { service.move(authentication, "g1", move) }
            .isInstanceOf(IllegalStateException::class.java)
    }

    /** Mockito's matchers return null; Kotlin's non-null parameters need the cast. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun publishedTo(destination: String): List<Any> {
        val events = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture())

        return events.allValues
            .filterIsInstance<StompSendEvent>()
            .filter { it.destination == destination }
            .map { it.payload }
    }
}
