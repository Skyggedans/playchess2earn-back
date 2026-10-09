package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.CreateLiveKitRoomEvent
import com.playchess2earn.chess.shared.event.EvaluatePositionEvent
import com.playchess2earn.chess.shared.event.StartRecordingEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willAnswer
import org.mockito.Mockito.mock
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A round's START frame does not wait for the video service (EG-524).
 *
 * The frame is what tells the new white "your move", and the first-move
 * deadline (EG-492) is already running when it is due: a rematch arms it in
 * the CONFIRM's transaction. The room and the recording were asked for first,
 * and their listeners ran on the publishing thread, each LiveKit call with
 * three attempts. A LiveKit that hung held the frame for the full client
 * timeouts, and past 30 s the sweep voided round 2 against a white who never
 * saw it start, with the no-show penalty.
 *
 * The publisher here stands in for those listeners as they were: it holds the
 * caller on every video event until the test lets it go, as a LiveKit that
 * accepts the connection and never answers did.
 */
class GameServiceStartFrameTest {
    private val trail = CopyOnWriteArrayList<String>()
    private val publisher = HungVideo(trail)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate =
        (mock(RedisTemplate::class.java) as RedisTemplate<String, Any>).also {
            given(it.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        }

    private val cacheManager =
        mock(CacheManager::class.java).also {
            given(it.getCache(anyString())).willReturn(mock(Cache::class.java))
        }

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = mock(GameRepository::class.java),
            gamePresenceService = gamePresenceService,
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = publisher,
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
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    private val white = User(id = 1L, email = "u1@example.com", nickname = "u1", roles = listOf(UserRole.USER))
    private val black = User(id = 2L, email = "u2@example.com", nickname = "u2", roles = listOf(UserRole.USER))

    private val lobby =
        LobbyGame(
            id = GAME,
            bet = BigDecimal("10"),
            timeLimit = GameTimeLimit.LIMITED,
            time = 180_000,
            variant = GameVariant.CLASSIC,
            recordable = true,
            side = GameSideSelection.RANDOM,
            creatorNickname = "u1",
            type = GameType.PUBLIC,
            creator = white,
            whitePlayer = white,
            blackPlayer = black,
        )

    @BeforeEach
    fun tracePresence() {
        willAnswer { trail.add("presence") }.given(gamePresenceService).publishSnapshot(GAME)
    }

    @AfterEach
    fun answerTheVideoService() {
        publisher.answer()
    }

    @Test
    @GameRule("GR-FRAME-13")
    fun `a rematch's round starts on the board while the video service has not answered`() {
        // Round 2 of a recordable board, as the CONFIRM committed it: the seats
        // swapped, the board at START and the new white's deadline running.
        val roundTwo = board(round = 2, status = GameStatus.START)

        given(self.persistInteraction(nn(any()), anyString(), nn(any())))
            .willReturn(
                GameService.InteractionOutcome(
                    game = board(round = 1, status = GameStatus.DRAW),
                    updatedGame = roundTwo,
                    gameDto = StompGameDto(id = GAME, status = GameStatus.START, currentRoundNumber = 2),
                ),
            )

        val confirming = thread(name = "stomp-inbound") { service.processInteraction(authentication, GAME, confirm()) }

        assertThat(publisher.awaitStart(round = 2))
            .`as`("round 2's START frame, with LiveKit not answering (trail %s)", trail)
            .isTrue()
        assertThat(trail.takeWhile { !it.startsWith("video") })
            .`as`("what the table was told before the video service was asked")
            .containsExactlyInAnyOrder("frame START r2", "evaluation r2", "presence")

        publisher.answer()
        confirming.join(JOIN_MS)

        assertThat(confirming.isAlive).isFalse()
        assertThat(trail.filter { it.startsWith("video") })
            .`as`("the room and its recording are still asked for, in that order")
            .containsExactly("video room", "video recording r2")
    }

    @Test
    fun `round 1 starts on the board while the video service has not answered`() {
        given(self.saveGame(nn(any(Game::class.java))))
            .willReturn(StompGameDto(id = GAME, status = GameStatus.START, currentRoundNumber = 1))

        val starting = thread(name = "lobby-ready") { service.createGame(lobby) }

        assertThat(publisher.awaitStart(round = 1))
            .`as`("round 1's START frame, with LiveKit not answering (trail %s)", trail)
            .isTrue()

        publisher.answer()
        starting.join(JOIN_MS)

        assertThat(starting.isAlive).isFalse()
        assertThat(trail).containsExactly("frame START r1", "evaluation r1", "video room", "video recording r1")
    }

    private fun board(
        round: Int,
        status: GameStatus,
    ) = Game(
        id = GAME,
        lobby = lobby,
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = status,
        currentRoundNumber = round,
        currentSide = GameSide.WHITE,
        whitePlayerNickname = "u1",
        blackPlayerNickname = "u2",
        fen = START_FEN,
    )

    private fun confirm() = StompGameInteractionDto(interaction = GameInteraction.REMATCH, action = GameAction.CONFIRM)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /**
     * The video listeners as they ran before EG-524, against a LiveKit that
     * accepts and never answers: synchronous, on the publishing thread.
     */
    private class HungVideo(
        private val trail: MutableList<String>,
    ) : ApplicationEventPublisher {
        private val answered = CountDownLatch(1)
        private val starts = CopyOnWriteArrayList<Int>()
        private val startSeen = Object()

        override fun publishEvent(event: Any) {
            when (event) {
                is StompSendEvent -> frame(event.payload)
                is EvaluatePositionEvent -> trail.add("evaluation r${event.roundNumber}")
                is CreateLiveKitRoomEvent -> video("video room")
                is StartRecordingEvent -> video("video recording r${event.roundNumber}")
            }
        }

        private fun frame(payload: Any) {
            val dto = payload as? StompGameDto ?: return

            trail.add("frame ${dto.status} r${dto.currentRoundNumber}")

            if (dto.status == GameStatus.START) {
                synchronized(startSeen) {
                    starts.add(dto.currentRoundNumber ?: 0)
                    startSeen.notifyAll()
                }
            }
        }

        private fun video(what: String) {
            trail.add(what)
            answered.await(HUNG_MS, TimeUnit.MILLISECONDS)
        }

        fun awaitStart(round: Int): Boolean {
            val until = System.currentTimeMillis() + FRAME_DUE_MS

            synchronized(startSeen) {
                while (round !in starts) {
                    val left = until - System.currentTimeMillis()

                    if (left <= 0) return false

                    startSeen.wait(left)
                }
            }

            return true
        }

        fun answer() = answered.countDown()
    }

    companion object {
        private const val GAME = "g1"
        private const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        /** Far more than a frame ever takes; far less than the first-move deadline. */
        private const val FRAME_DUE_MS = 2_000L

        /** A LiveKit that never answers, cut short so a red run ends. */
        private const val HUNG_MS = 10_000L

        private const val JOIN_MS = 5_000L
    }
}
