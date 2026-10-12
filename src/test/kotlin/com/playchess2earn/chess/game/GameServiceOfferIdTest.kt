package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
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
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.math.BigDecimal

/**
 * An offer's id stands exactly as long as the offer does (EG-478).
 *
 * The id is minted by every OFFER and framed as `oid`; an answer echoes it,
 * and one naming another offer than the one standing is refused. Nothing in
 * the service clears it by hand: the save does, whenever the row it writes has
 * no offer standing — so an accept, a decline, a resignation, a move made over
 * the offer or a new round all take it along, and no frame names an offer
 * that is gone.
 */
class GameServiceOfferIdTest {
    private val entityManager = mock(EntityManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>
    private val cacheManager = mock(CacheManager::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = entityManager,
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository =
                mock(GameRepository::class.java).also {
                    // The row's series score, which every save frames (EG-549).
                    given(it.findSeriesScore(anyString())).willReturn(SeriesScoreCounters(0, 0))
                },
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            ratingService = mock(RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = mock(UserService::class.java),
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = mock(GameService::class.java),
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = mock(ReputationPort::class.java),
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    @BeforeEach
    fun stubInfrastructure() {
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(gameMapper.mapToStompDto(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
    }

    @Test
    fun `an offer that stands is saved with its id, and one that has gone takes its id along`() {
        service.saveGame(board(GameStatus.OFFER_DRAW, offerNickname = "bob", offerId = "6f1c0e2a"))
        // An accept, a decline, a resignation or a move over the offer: each
        // saves the row with the offer's name cleared and its id left as it was.
        service.saveGame(board(GameStatus.PROGRESS, offerNickname = null, offerId = "6f1c0e2a"))

        val persisted = ArgumentCaptor.forClass(Game::class.java)

        verify(entityManager, times(2)).persist(nn(persisted.capture()))
        assertThat(persisted.allValues.map { it.offerId }).containsExactly("6f1c0e2a", null)
    }

    private fun board(
        status: GameStatus,
        offerNickname: String?,
        offerId: String?,
    ) = Game(
        id = GAME,
        lobby =
            LobbyGame(
                id = GAME,
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.UNLIMITED,
                time = 0,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = "alice",
                type = GameType.PUBLIC,
                creator = alice,
                whitePlayer = alice,
                blackPlayer = bob,
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.UNLIMITED,
        status = status,
        offerNickname = offerNickname,
        offerId = offerId,
        whitePlayerNickname = "alice",
        blackPlayerNickname = "bob",
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val GAME = "g1"
    }
}
