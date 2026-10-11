package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.SettlementSummary
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.shared.redis.WindowHit
import com.playchess2earn.chess.shared.redis.stubWindowCounter
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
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
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.time.Duration
import java.util.Optional
import java.util.stream.Stream

/**
 * Any command that arrives after the flag of the side to move has fallen
 * (EG-516, owner decision 2 of 2026-10-05).
 *
 * No command read the clock. A flagged player could accept the draw standing
 * on the board, a granted takeback put both clocks back and armed the deadline
 * again, and a gift of +15 s brought a fallen flag back to life -- each of
 * them in the moment before the sweep came round. Now every command on a
 * board whose clock has run out first settles the round as lost on time, as
 * the sweep would, and is then refused. That includes a resignation by the
 * side whose flag has not fallen: they win on time, which is what the board
 * already said.
 */
class GameServiceLateCommandTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val cache = mock(Cache::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val runningGamesService = mock(RunningGamesService::class.java)
    private val userService = mock(UserService::class.java)
    private val registry = SimpleMeterRegistry()

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val values = mock(ValueOperations::class.java) as ValueOperations<String, Any>

    /** Each "+15 s" counted against its giver's cap. */
    private val counted = mutableListOf<WindowHit>()

    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = gamePresenceService,
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = mock(MaintenanceStatePort::class.java),
            ratingService = ratingService,
            redisTemplate = redisTemplate,
            runningGamesService = runningGamesService,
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
            timeoutMetrics = GameTimeoutMetrics(registry, GameTimeoutProperties(frozenClock = Duration.ofSeconds(60))),
            now = { NOW },
        )

    @BeforeEach
    fun stubInfrastructure() {
        given(cacheManager.getCache(anyString())).willReturn(cache)
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(redisTemplate.opsForValue()).willReturn(values)
        stubWindowCounter(redisTemplate) { hit ->
            counted += hit

            1L
        }
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(StompGameDto(id = GAME))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(StompGameShortDto(id = GAME))
        given(gamePresenceService.offlineDeadlines(GAME)).willReturn(emptyMap())
        given(ratingService.settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString()))
            .willReturn(RatingService.Settlement(whiteDelta = -8, blackDelta = 8, whiteAfter = 1492, blackAfter = 1508))
        given(moneyService.settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), nn(any())))
            .willReturn(SettlementSummary(stake = BigDecimal("10"), rake = BigDecimal("0.50"), settled = true))
    }

    // ---- the flag has fallen -----------------------------------------------------

    @Test
    @GameRule("GR-CLOCK-11")
    fun `a draw accepted after the flag is a loss on time for the side whose flag fell`() {
        // Bob offered a draw; white's 500 ms ran out 1.5 s ago; alice accepts.
        stub(ALICE, board(status = GameStatus.OFFER_DRAW))

        val outcome = interact(GameInteraction.DRAW, GameAction.CONFIRM)

        assertThat(outcome.flagFell).isTrue()

        val saved = savedGame()

        assertThat(saved.status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.TIMEOUT)
        assertThat(saved.winnerSide).isEqualTo(GameSide.BLACK)
        assertThat(saved.whitePlayerTime).isZero()
        assertThat(saved.currentSide).isNull()
        verify(ratingService).settle(nn(any()), nn(any()), nn(any()), eq(0.0), anyString())
        assertThat(count(GameTimeoutMetrics.CLOCK)).isEqualTo(1.0)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("commandsAfterTheFlag")
    fun `every command after the flag settles it first`(
        @Suppress("UNUSED_PARAMETER") case: String,
        sender: User,
        status: GameStatus,
        interaction: GameInteraction,
        action: GameAction,
    ) {
        stub(sender, board(status = status))

        val outcome = interact(interaction, action)

        assertThat(outcome.flagFell).isTrue()
        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(savedGame().winnerSide).isEqualTo(GameSide.BLACK)
    }

    @Test
    fun `a takeback granted after the flag puts no clock back and arms no deadline`() {
        // A granted takeback restores both clocks and arms the side to move
        // again -- the flag would have been forgotten.
        stub(ALICE, board(status = GameStatus.OFFER_REVERT_MOVE))

        val outcome = interact(GameInteraction.REVERT_MOVE, GameAction.CONFIRM)

        assertThat(outcome.flagFell).isTrue()
        assertThat(savedGame().moves).hasSize(2)
        verify(zSet, never()).add(anyString(), nn(any()), anyDouble())
    }

    @Test
    fun `a gift of time after the flag brings nothing back`() {
        // Bob gives alice +15 s after her flag fell: the deadline used to be
        // pushed out by 15 s (ZINCRBY) and the flag was gone.
        stub(BOB, board())

        val outcome = interact(GameInteraction.ADD_TIME, GameAction.OFFER)

        assertThat(outcome.flagFell).isTrue()
        assertThat(savedGame().whitePlayerTime).isZero()
        verify(zSet, never()).incrementScore(anyString(), nn(any()), anyDouble())
        assertThat(counted).isEmpty()
    }

    @Test
    fun `the side whose flag stands, resigning after the other's fell, wins on time`() {
        // The board already said bob had won; the owner accepted that his
        // resignation, arriving after it, does not take that back.
        stub(BOB, board())

        val outcome = interact(GameInteraction.RESIGN, GameAction.OFFER)

        assertThat(outcome.flagFell).isTrue()

        val saved = savedGame()

        assertThat(saved.status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(saved.winnerSide).isEqualTo(GameSide.BLACK)
        assertThat(saved.concludedBy).isNull()
    }

    // ---- what the flag does not touch ------------------------------------------

    @Test
    fun `with time left a draw accepted is a draw`() {
        stub(ALICE, board(whiteTime = 180_000, status = GameStatus.OFFER_DRAW))

        val outcome = interact(GameInteraction.DRAW, GameAction.CONFIRM)

        assertThat(outcome.flagFell).isFalse()
        assertThat(savedGame().status).isEqualTo(GameStatus.DRAW)
        assertThat(savedGame().conclusionReason).isEqualTo(GameConclusionReason.AGREEMENT)
    }

    @Test
    fun `before both sides have moved no clock runs, and an abort is an abort`() {
        // White's 1.e4 was 30 s ago with 20 s on black's clock; black aborts.
        stub(BOB, board(blackTime = 20_000, lastPlyAgoMs = 30_000, status = GameStatus.START, plies = 1))

        val outcome = interact(GameInteraction.CANCEL_GAME, GameAction.OFFER)

        assertThat(outcome.flagFell).isFalse()
        assertThat(savedGame().status).isEqualTo(GameStatus.CANCEL)
    }

    @Test
    fun `a command from a round the board has left settles nothing`() {
        stub(BOB, board())

        assertThatThrownBy { interact(GameInteraction.RESIGN, GameAction.OFFER, roundNumber = 2) }
            .isInstanceOfSatisfying(GameException::class.java) { assertThat(it.code).isEqualTo(StompErrorCode.ROUND_MISMATCH) }

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(ratingService, moneyService)
    }

    // ---- after the commit ----------------------------------------------------------

    @Test
    fun `the command is refused as the sweep's loser's would be, and the table gets the timeout`() {
        val settled =
            board().copy(
                status = GameStatus.TIMEOUT,
                conclusionReason = GameConclusionReason.TIMEOUT,
                winnerSide = GameSide.BLACK,
                currentSide = null,
                whitePlayerTime = 0,
            )
        val frame = StompGameDto(id = GAME, status = GameStatus.TIMEOUT)
        val shortFrame = StompGameShortDto(id = GAME, status = GameStatus.TIMEOUT)

        given(self.persistInteraction(nn(any()), anyString(), nn(any())))
            .willReturn(GameService.InteractionOutcome(game = board(), updatedGame = settled, gameDto = frame, flagFell = true))
        given(gameMapper.mapToStompShortDto(frame)).willReturn(shortFrame)

        assertThatThrownBy {
            service.processInteraction(authentication, GAME, StompGameInteractionDto(GameAction.OFFER, GameInteraction.ADD_TIME))
        }.isInstanceOfSatisfying(GameException::class.java) { assertThat(it.code).isEqualTo(StompErrorCode.GAME_NOT_STARTED) }

        assertThat(publishedTo("/topic/game/$GAME")).containsExactly(shortFrame)
        verify(runningGamesService).refreshAfterCommit(settled)
    }

    // ---- fixtures -----------------------------------------------------------------

    private fun stub(
        sender: User,
        game: Game,
    ) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game))
    }

    private fun interact(
        interaction: GameInteraction,
        action: GameAction,
        roundNumber: Int = 0,
    ): GameService.InteractionOutcome =
        service.persistInteraction(
            authentication,
            GAME,
            StompGameInteractionDto(action = action, interaction = interaction, roundNumber = roundNumber),
        )

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self, atLeastOnce()).saveGame(nn(saved.capture()))

        return saved.value
    }

    private fun publishedTo(destination: String): List<Any> {
        val events = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture())

        return events.allValues
            .filterIsInstance<StompSendEvent>()
            .filter { it.destination == destination }
            .map { it.payload }
    }

    private fun count(kind: String) = registry.counter(GameTimeoutMetrics.METER, "kind", kind).count()

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /**
     * A staked board alice (white) and bob (black) are playing: 1.e4 e5 by
     * default, black's reply [lastPlyAgoMs] before [NOW], white to move with
     * [whiteTime] stored -- by default white's flag fell 1.5 s ago. An offer on
     * the board is bob's.
     */
    private fun board(
        whiteTime: Int = 500,
        blackTime: Int = 180_000,
        lastPlyAgoMs: Long = 2_000,
        status: GameStatus = GameStatus.PROGRESS,
        plies: Int = 2,
    ): Game {
        val lastPlyAt = NOW - lastPlyAgoMs
        val record = listOf(Triple("e2", "e4", 'P'), Triple("e7", "e5", 'p')).take(plies)
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal("10"),
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 180_000,
                        variant = GameVariant.CLASSIC,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = ALICE,
                        whitePlayer = ALICE,
                        blackPlayer = BOB,
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                offerNickname = if (status == GameStatus.OFFER_DRAW || status == GameStatus.OFFER_REVERT_MOVE) "bob" else null,
                currentSide = if (plies % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                sans = record.joinToString(" ") { it.second },
                halfMoves = plies,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
                whitePlayerTime = whiteTime,
                blackPlayerTime = blackTime,
            )

        return game.copy(
            allMoves =
                record.mapIndexed { index, (from, to, piece) ->
                    GameMove(
                        gameId = GAME,
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = from,
                        toSquare = to,
                        piece = piece,
                        san = to,
                        uci = from + to,
                        side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                        time = lastPlyAt - (record.lastIndex - index) * 5_000L,
                        whitePlayerTime = whiteTime,
                        blackPlayerTime = blackTime,
                    )
                },
        )
    }

    companion object {
        private const val GAME = "g1"

        /** The service's "now", injected so the flag falls where the board says. */
        private const val NOW = 1_790_000_000_000L

        private val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        private val BOB = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

        /** Every command a player can send on a board in play, white's flag fallen. */
        @JvmStatic
        fun commandsAfterTheFlag(): Stream<Arguments> =
            Stream.of(
                Arguments.of("the flagged side offers a draw", ALICE, GameStatus.PROGRESS, GameInteraction.DRAW, GameAction.OFFER),
                Arguments.of("the other side offers a draw", BOB, GameStatus.PROGRESS, GameInteraction.DRAW, GameAction.OFFER),
                Arguments.of("the flagged side declines a draw", ALICE, GameStatus.OFFER_DRAW, GameInteraction.DRAW, GameAction.CANCEL),
                Arguments.of(
                    "the flagged side asks for a takeback",
                    ALICE,
                    GameStatus.PROGRESS,
                    GameInteraction.REVERT_MOVE,
                    GameAction.OFFER,
                ),
                Arguments.of(
                    "the flagged side declines a takeback",
                    ALICE,
                    GameStatus.OFFER_REVERT_MOVE,
                    GameInteraction.REVERT_MOVE,
                    GameAction.CANCEL,
                ),
                Arguments.of("the flagged side gives time", ALICE, GameStatus.PROGRESS, GameInteraction.ADD_TIME, GameAction.OFFER),
                Arguments.of("the flagged side resigns", ALICE, GameStatus.PROGRESS, GameInteraction.RESIGN, GameAction.OFFER),
                Arguments.of(
                    "a resignation over a granted takeback",
                    ALICE,
                    GameStatus.REVERT_MOVE,
                    GameInteraction.RESIGN,
                    GameAction.OFFER,
                ),
            )
    }
}
