package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.CreateLiveKitRoomEvent
import com.playchess2earn.chess.shared.event.DeleteLiveKitRoomEvent
import com.playchess2earn.chess.shared.event.StartRecordingEvent
import com.playchess2earn.chess.shared.event.StopRecordingEvent
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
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
import org.mockito.Mockito.atLeastOnce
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
 * The room events of a recorded board name their round (EG-546).
 *
 * Every round of a rematch series plays in the one room named after the game,
 * so a room event that names only the game cannot tell its round from the
 * next; the listener reads the round off the event to leave a later round's
 * room and egress alone.
 */
class GameServiceRoomRoundTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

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
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = mock(MaintenanceStatePort::class.java),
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
        given(userService.getAuthenticatedUser(authentication)).willReturn(ALICE)
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(StompGameDto(id = GAME))
    }

    @Test
    fun `a recorded board's new game asks for the room of round 1`() {
        service.createGame(LOBBY)

        // The id is the database's to give; the round is what matters here.
        assertThat(published().filterIsInstance<CreateLiveKitRoomEvent>()).singleElement().extracting { it.roundNumber }.isEqualTo(1)
        assertThat(published().filterIsInstance<StartRecordingEvent>()).singleElement().extracting { it.roundNumber }.isEqualTo(1)
    }

    @Test
    fun `a confirmed rematch asks for the room of the round it starts`() {
        val rematch = StompGameInteractionDto(interaction = GameInteraction.REMATCH, action = GameAction.CONFIRM)
        val round2 = board(round = 2, GameStatus.START)

        given(self.persistInteraction(authentication, GAME, rematch))
            .willReturn(GameService.InteractionOutcome(board(round = 1, GameStatus.OFFER_REMATCH), round2, StompGameDto(id = GAME)))

        service.processInteraction(authentication, GAME, rematch)

        assertThat(published()).contains(CreateLiveKitRoomEvent(GAME, roundNumber = 2), StartRecordingEvent(GAME, 2))
    }

    @Test
    fun `a round that ends lets go of the room for that round`() {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(round = 2, GameStatus.PROGRESS)))

        service.persistInteraction(
            authentication,
            GAME,
            StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.RESIGN),
        )

        assertThat(published()).contains(StopRecordingEvent(GAME, 2), DeleteLiveKitRoomEvent(GAME, roundNumber = 2))
    }

    private fun published(): List<Any> {
        val events = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, atLeastOnce()).publishEvent(nn(events.capture()))

        return events.allValues
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val GAME = "g1"

        val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        val BOB = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

        /** A casual, recorded, untimed board: alice white, bob black. */
        val LOBBY =
            LobbyGame(
                id = GAME,
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.UNLIMITED,
                variant = GameVariant.CLASSIC,
                recordable = true,
                side = GameSideSelection.RANDOM,
                creatorNickname = "alice",
                type = GameType.PUBLIC,
                creator = ALICE,
                whitePlayer = ALICE,
                blackPlayer = BOB,
            )

        fun board(
            round: Int,
            status: GameStatus,
        ) = Game(
            id = GAME,
            lobby = LOBBY,
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.UNLIMITED,
            status = status,
            currentRoundNumber = round,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
        )
    }
}
