package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.notification.LiveNotifications
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.InMemoryOutbox
import com.playchess2earn.chess.shared.event.NoTransactions
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.aopalliance.intercept.MethodInterceptor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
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
import java.lang.reflect.InvocationTargetException
import java.math.BigDecimal
import java.util.Optional

/**
 * A move on a correspondence board nudges the player now on move as soon as
 * the move commits (EG-547).
 *
 * `GameService.move` published the nudge after `persistMove`'s transaction had
 * committed. `NotificationService.onYourMove` is a module listener, which
 * Spring skips while no transaction runs, and Modulith stores the publication
 * all the same: the nudge came only when the resubmission job (EG-510) picked
 * the row up, five minutes or more after the move. By then the player had
 * often moved, and the late nudge was dropped.
 *
 * Driven through Modulith's own multicaster and registry into the real
 * listener ([LiveNotifications]). The service is the hand-built one behind
 * Spring's transaction proxy, so the transaction is opened by the production
 * annotation; only the save, which needs a database, is stood in for.
 */
class YourMoveNudgeLiveTest {
    private val notifications = LiveNotifications()
    private val cacheManager = mock(CacheManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val authentication = mock(Authentication::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @BeforeEach
    fun stub() {
        // An empty board cache: the position is rebuilt from the game's SAN list.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(StompGameShortDto(id = GAME))
        given(userService.getAuthenticatedUser(authentication)).willReturn(ALICE)
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(GameSide.WHITE)))

        given(notifications.users.findById(ALICE.id!!)).willReturn(Optional.of(ALICE))
        given(notifications.users.findById(BOB.id!!)).willReturn(Optional.of(BOB))
        given(notifications.lobbies.findById(GAME)).willReturn(Optional.of(LOBBY))
        // As the move left it: black on move.
        given(notifications.games.findById(GAME)).willReturn(Optional.of(board(GameSide.BLACK)))
    }

    @Test
    @GameRule("GR-INTER-21")
    fun `a move on a correspondence board has nudged the player now on move by the time it returns`() {
        notifications.runner.run { context ->
            val outbox = context.getBean(InMemoryOutbox::class.java)

            gamesPublishingTo(context).move(
                authentication,
                GAME,
                StompGameMoveDto(fromSquare = "g1", toSquare = "f3", uci = "g1f3", time = 0L, number = 3),
            )

            verify(notifications.self).deliverYourMove(BOB, ALICE, LOBBY, listOf(GAME, 1, 3))
            assertThat(outbox.created).`as`("the nudge's publication").hasSize(1)
            assertThat(outbox.findIncompletePublications()).`as`("publications left for the resubmission job").isEmpty()
        }
    }

    /** The service as the context holds it: behind its transaction proxy, which is also what `self` calls. */
    private fun gamesPublishingTo(events: ApplicationEventPublisher): GameService {
        lateinit var proxied: GameService

        val self =
            mock(GameService::class.java) { call ->
                try {
                    call.method.invoke(proxied, *call.arguments)
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            }
        val service =
            GameService(
                cacheManager = cacheManager,
                entityManager = mock(EntityManager::class.java),
                gameMapper = gameMapper,
                gameMoveMapper = mock(GameMoveMapper::class.java),
                gameRepository = gameRepository,
                gamePresenceService = mock(GamePresenceService::class.java),
                gameRoundRepository = mock(GameRoundRepository::class.java),
                lichessMapper = object : LichessMapper() {},
                eventPublisher = events,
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

        proxied = transactional(service, NoTransactions(), SAVE_STANDS_IN)

        return proxied
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val GAME = "g1"

        val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        val BOB = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

        /** An untimed board: alice white, bob black. */
        val LOBBY =
            LobbyGame(
                id = GAME,
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.UNLIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = "alice",
                type = GameType.PUBLIC,
                creator = ALICE,
                whitePlayer = ALICE,
                blackPlayer = BOB,
            )

        /** The save writes through an EntityManager; the transaction around it is the point here. */
        val SAVE_STANDS_IN =
            MethodInterceptor { call ->
                if (call.method.name == "saveGame") StompGameDto(id = GAME) else call.proceed()
            }

        /** After 1.e4 e5 with [onMove] to play. */
        fun board(onMove: GameSide): Game {
            val game =
                Game(
                    id = GAME,
                    lobby = LOBBY,
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.UNLIMITED,
                    status = GameStatus.PROGRESS,
                    currentSide = onMove,
                    sans = "e4 e5",
                    halfMoves = 2,
                    whitePlayerNickname = "alice",
                    blackPlayerNickname = "bob",
                )

            return game.copy(
                allMoves =
                    listOf("e2" to "e4", "e7" to "e5").mapIndexed { index, (from, to) ->
                        GameMove(
                            gameId = GAME,
                            roundNumber = 1,
                            number = index + 1,
                            game = game,
                            fromSquare = from,
                            toSquare = to,
                            piece = if (index == 0) 'P' else 'p',
                            san = to,
                            uci = from + to,
                            side = if (index == 0) GameSide.WHITE else GameSide.BLACK,
                            time = 0L,
                            whitePlayerTime = 0,
                            blackPlayerTime = 0,
                        )
                    },
            )
        }
    }
}
