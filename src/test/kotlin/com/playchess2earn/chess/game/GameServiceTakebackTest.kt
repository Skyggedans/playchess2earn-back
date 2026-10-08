package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.GameService.LichessCacheEntry
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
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
import com.playchess2earn.scalachesswrapper.LichessGame
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.cache.concurrent.ConcurrentMapCache
import org.springframework.cache.transaction.TransactionAwareCacheDecorator
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.Optional
import java.util.concurrent.TimeUnit

/**
 * A granted takeback rewinds the record, not only the board.
 *
 * The row's SAN list is what rebuilds the board once the cache is cold (a
 * correspondence board a day later, a Redis restart). The takeback used to
 * rewind the position, the clocks and the move rows and leave the SAN list
 * one ply ahead — so the rebuilt board put the wrong side on move, and with
 * the turn guard that side was then refused NOT_YOUR_TURN for good.
 *
 * It also takes back the ply it says it does (EG-539). The moves come back
 * from the database in the order their rows lie on disk, not by ply, and the
 * position came from the board cache, not from the row: a takeback granted
 * right after the requester's move kept the wrong ply on a stand where the
 * rows lay e5, e4, Nf3 -- the record lost e5 and Nf3 while the board lost
 * only Nf3, and the next move was refused as out of order.
 *
 * The board cache here is what production runs: transaction-aware, so a write
 * made inside a transaction lands after its commit -- and one made from an
 * after-commit callback, while the transaction's synchronizations are still
 * open, is registered for a second after-commit that never comes. The commits
 * are Spring's own, over no resource.
 */
class GameServiceTakebackTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val boardCache = TransactionAwareCacheDecorator(ConcurrentMapCache(BOARD_CACHE))
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)
    private val bobsAuthentication = mock(Authentication::class.java)

    private val transactions =
        TransactionTemplate(
            object : AbstractPlatformTransactionManager() {
                override fun doGetTransaction(): Any = Any()

                override fun doBegin(
                    transaction: Any,
                    definition: TransactionDefinition,
                ) = Unit

                override fun doCommit(status: DefaultTransactionStatus) = Unit

                override fun doRollback(status: DefaultTransactionStatus) = Unit
            },
        )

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
            now = { NOW },
        )

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    @BeforeEach
    fun stubInfrastructure() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(alice)
        given(userService.getAuthenticatedUser(bobsAuthentication)).willReturn(bob)
        // An empty board cache unless a test fills it: the position is rebuilt
        // from the game's SAN list.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(cacheManager.getCache(BOARD_CACHE)).willReturn(boardCache)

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

    @Test
    @GameRule("GR-INTER-19")
    fun `a takeback granted right after the requester's move takes back exactly that move`() {
        // Bob, white, plays 2.Nf3 and asks for it back at once; alice grants
        // it. The rows came back as they lay on the stand -- e5, e4, Nf3 -- and
        // the cache already holds Nf3.
        given(gameRepository.findById(GAME))
            .willReturn(Optional.of(board(listOf(e4, e5, nf3), white = "bob", loadOrder = listOf(2, 1, 3))))
        cacheHolds("e4", "e5", "Nf3")

        committed { grant() }

        val saved = savedGame()
        assertThat(saved.moves.sortedBy { it.number }.map { it.uci }).containsExactly("e2e4", "e7e5")
        assertThat(saved.sans).isEqualTo("e4 e5")
        assertThat(saved.fen).isEqualTo(positionAfter("e4", "e5"))
        assertThat(saved.halfMoves).isEqualTo(2)
        assertThat(saved.currentSide).isEqualTo(GameSide.WHITE)
        // The clocks as they stood after e5, not after e4.
        assertThat(saved.whitePlayerTime).isEqualTo(299_000)
        assertThat(saved.blackPlayerTime).isEqualTo(298_000)
        assertThat(cachedSans()).containsExactly("e4", "e5")

        // White plays again from ply 3, on the board the takeback cached, and
        // the move is accepted as ply 3.
        given(gameRepository.findById(GAME)).willReturn(Optional.of(saved))
        clearInvocations(self)

        service.persistMove(
            bobsAuthentication,
            GAME,
            StompGameMoveDto(fromSquare = "d2", toSquare = "d4", uci = "d2d4", time = 0L, number = 3),
        )

        val next = savedGame()
        assertThat(next.moves.sortedBy { it.number }.map { it.uci }).containsExactly("e2e4", "e7e5", "d2d4")
        assertThat(next.sans).isEqualTo("e4 e5 d4")
    }

    @ParameterizedTest(name = "cache {0}")
    @ValueSource(strings = ["e4 e5 Nf3 Nc6", "e4 e5"])
    fun `a board cache a ply ahead of the row or behind it does not decide what is taken back`(cached: String) {
        // The row holds 1.e4 e5 2.Nf3, in ply order; the cache is a move ahead
        // of it (a move committed and cached, its row not yet read) or a move
        // behind (the requester's move committed, its cache write still due).
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(listOf(e4, e5, nf3), white = "bob")))
        cacheHolds(*cached.split(" ").toTypedArray())

        committed { grant() }

        val saved = savedGame()
        assertThat(saved.moves.sortedBy { it.number }.map { it.uci }).containsExactly("e2e4", "e7e5")
        assertThat(saved.sans).isEqualTo("e4 e5")
        assertThat(saved.fen).isEqualTo(positionAfter("e4", "e5"))
        assertThat(saved.halfMoves).isEqualTo(2)
        assertThat(saved.currentSide).isEqualTo(GameSide.WHITE)
        // The row wins, and the cache is rebuilt from it.
        assertThat(cachedSans()).containsExactly("e4", "e5")
    }

    @Test
    fun `nothing reaches the board cache before the takeback commits, and a rollback leaves it alone`() {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(listOf(e4, e5, nf3), white = "bob")))
        cacheHolds("e4", "e5", "Nf3")

        // A takeback that rolls back -- a stale write, a failed flush -- must
        // leave the cache on the position the row still holds.
        transactions.executeWithoutResult { status ->
            grant()

            assertThat(cachedSans()).containsExactly("e4", "e5", "Nf3")
            verify(redisTemplate, never()).expire(eq("$BOARD_CACHE::$GAME"), anyLong(), nn(any(TimeUnit::class.java)))
            status.setRollbackOnly()
        }

        assertThat(cachedSans()).containsExactly("e4", "e5", "Nf3")
        verify(redisTemplate, never()).expire(eq("$BOARD_CACHE::$GAME"), anyLong(), nn(any(TimeUnit::class.java)))

        committed { grant() }

        assertThat(cachedSans()).containsExactly("e4", "e5")
        verify(redisTemplate).expire(eq("$BOARD_CACHE::$GAME"), anyLong(), nn(any(TimeUnit::class.java)))
    }

    private fun grant() {
        service.persistInteraction(
            authentication,
            GAME,
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.REVERT_MOVE),
        )
    }

    /** Runs [block] in a transaction that commits, as the STOMP command's does. */
    private fun committed(block: () -> Unit) = transactions.executeWithoutResult { block() }

    /** Fills the board cache outside any transaction, so it lands at once. */
    private fun cacheHolds(vararg sans: String) = boardCache.put(GAME, LichessCacheEntry(variant = VARIANT, sans = sans.toList()))

    private fun cachedSans(): List<String>? = boardCache.get(GAME, LichessCacheEntry::class.java)?.sans

    private fun positionAfter(vararg sans: String): String = LichessGame.create(VARIANT, sans.toList()).fen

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
    private val nf3 = Ply("g1", "f3", 'N', "Nf3")

    /**
     * Bob's takeback request stands over [plies]; alice grants it. Untimed with alice white, as before EG-539;
     * with [white] = bob, a five-minute game in which each ply was played a
     * second after the last and cost white one second and black two -- so
     * every ply leaves its own pair of clocks. [loadOrder] lists the plies by
     * number in the order the rows come back.
     */
    private fun board(
        plies: List<Ply>,
        white: String = "alice",
        loadOrder: List<Int> = plies.indices.map { it + 1 },
    ): Game {
        val black = if (white == "alice") "bob" else "alice"
        val timed = white == "bob"
        val timeLimit = if (timed) GameTimeLimit.LIMITED else GameTimeLimit.UNLIMITED
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal.ZERO,
                        timeLimit = timeLimit,
                        time = 300_000,
                        variant = GameVariant.CLASSIC,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = alice,
                    ),
                allMoves = emptyList(),
                timeLimit = timeLimit,
                status = GameStatus.OFFER_REVERT_MOVE,
                offerNickname = "bob",
                sans = plies.joinToString(" ") { it.san },
                halfMoves = plies.size,
                whitePlayerNickname = white,
                blackPlayerNickname = black,
                currentSide = if (plies.size % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                whitePlayerTime = 300_000 - 1_000 * ((plies.size + 1) / 2),
                blackPlayerTime = 300_000 - 2_000 * (plies.size / 2),
            )

        val moves =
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
                    time = if (timed) NOW - 1_000L * (plies.size - index) else 0L,
                    whitePlayerTime = 300_000 - 1_000 * ((index + 2) / 2),
                    blackPlayerTime = 300_000 - 2_000 * ((index + 1) / 2),
                )
            }

        return game.copy(allMoves = loadOrder.map { number -> moves[number - 1] })
    }

    companion object {
        private const val GAME = "g1"
        private const val VARIANT = "standard"
        private const val BOARD_CACHE = "lichess_cache"
        private const val NOW = 1_800_000_000_000L
    }
}
