package com.playchess2earn.chess.game

import com.playchess2earn.chess.analysis.FenReplay
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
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
import com.playchess2earn.scalachesswrapper.LichessGame
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.clearInvocations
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
import kotlin.random.Random

/**
 * Random crazyhouse games, played ply by ply through [GameService.persistMove]
 * on a cold board cache — every ply lands on a board rebuilt from the SAN
 * record, drops and all — beside a board of their own.
 *
 * After every ply the saved position is the other board's. When a game ends,
 * the record answers for the rest of the server: the analysis replay
 * ([FenReplay]) reproduces every position from the rows, and taking back any
 * ply — the SAN record less its last move, as a granted takeback computes
 * it — gives the position before it. Drops are tried more often than their
 * share of the legal plies, so every game holds plenty of them.
 *
 * `PC2E_ZH_GAMES` sets the number of games (default [DEFAULT_GAMES]); a
 * failure names the seed and the plies so far.
 */
class CrazyhouseRandomGamesTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)
    private val lichessMapper = object : LichessMapper() {}

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = lichessMapper,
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

    private val games = System.getenv("PC2E_ZH_GAMES")?.toIntOrNull() ?: DEFAULT_GAMES

    @BeforeEach
    fun stubInfrastructure() {
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
    }

    @Test
    fun `random crazyhouse games replay on every board the server rebuilds`() {
        var drops = 0

        repeat(games) { seed -> drops += play(seed) }

        // Not a property of the rules — a property of this test: without
        // drops it would prove nothing about them.
        assertThat(drops).isGreaterThan(games * 5)
    }

    /** Plays game [seed] to its end or to [MAX_PLIES]; the drops it held. */
    private fun play(seed: Int): Int {
        val random = Random(seed)
        val board = LichessGame.create(CRAZYHOUSE)
        val plies = mutableListOf<String>()
        val fens = mutableListOf<String>()
        var game = newGame()

        while (plies.size < MAX_PLIES) {
            val uci = choose(board, random) ?: break
            val sender = if (board.currentColor == "white") ALICE else BOB

            play(board, uci)
            plies += uci
            fens += board.fen

            clearInvocations(self)
            given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
            given(gameRepository.findById(GAME)).willReturn(Optional.of(game))

            service.persistMove(authentication, GAME, dto(uci, plies.size))

            game = savedGame()

            assertThat(game.fen)
                .withFailMessage { "seed $seed, plies $plies: the server has ${game.fen}, the board ${board.fen}" }
                .isEqualTo(board.fen)

            if (game.status != GameStatus.START && game.status != GameStatus.PROGRESS) break
        }

        assertThat(FenReplay(lichessMapper).fensAfterEachPly(GameVariant.CRAZY_HOUSE, game.moves))
            .withFailMessage { "seed $seed, plies $plies: the analysis replay disagrees" }
            .isEqualTo(fens)

        val sans = game.sans?.split(" ").orEmpty()

        sans.indices.forEach { ply ->
            val takenBack = LichessGame.create(CRAZYHOUSE, sans.take(ply + 1)).also { it.undoMove() }
            val before = if (ply == 0) START_FEN else fens[ply - 1]

            assertThat(takenBack.fen)
                .withFailMessage { "seed $seed: taking back ply ${ply + 1} of $plies gives ${takenBack.fen}, not $before" }
                .isEqualTo(before)
        }

        return plies.count { it.contains('@') }
    }

    /** A legal ply: a drop, [DROP_PERCENT] percent of the time there is one. */
    private fun choose(
        board: LichessGame,
        random: Random,
    ): String? {
        val moves = board.legalMovesUci.toList()
        val drops = candidateDrops(board).shuffled(random)
        val wantsDrop = moves.isEmpty() || random.nextInt(100) < DROP_PERCENT
        val drop = if (wantsDrop) drops.firstOrNull { isLegal(board, it) } else null

        return drop ?: moves.randomOrNull(random) ?: drops.firstOrNull { isLegal(board, it) }
    }

    /** Every role the side to move holds, on every empty square: legal or not. */
    private fun candidateDrops(board: LichessGame): List<String> {
        val fields = board.fen.split(" ")
        val segments = fields[0].split("/")
        val isWhite = fields[1] == "w"
        val hand =
            segments
                .getOrNull(8)
                .orEmpty()
                .filter { it.isUpperCase() == isWhite }
                .map { it.uppercaseChar() }
                .toSet()
        val empty =
            segments.take(8).flatMapIndexed { index, rank ->
                val rankNumber = 8 - index
                var file = 0

                rank.filter { it != '~' }.flatMap { symbol ->
                    if (symbol.isDigit()) {
                        (0 until symbol.digitToInt()).map { "${'a' + file++}$rankNumber" }
                    } else {
                        file++
                        emptyList()
                    }
                }
            }

        return hand.flatMap { role -> empty.map { square -> "$role@$square" } }
    }

    private fun isLegal(
        board: LichessGame,
        drop: String,
    ): Boolean = runCatching { play(LichessGame.create(CRAZYHOUSE, board.sans), drop) }.isSuccess

    private fun play(
        board: LichessGame,
        uci: String,
    ) {
        if (uci.contains('@')) {
            board.drop(square(uci.substring(2)), uci[0].lowercaseChar())
        } else if (uci.length == 5) {
            board.move(square(uci.substring(0, 2)), square(uci.substring(2, 4)), uci[4])
        } else {
            board.move(square(uci.substring(0, 2)), square(uci.substring(2, 4)))
        }
    }

    private fun square(key: String): Int = LichessGame.getSquareFromKey(key).asInt

    private fun dto(
        uci: String,
        number: Int,
    ): StompGameMoveDto =
        if (uci.contains('@')) {
            StompGameMoveDto(toSquare = uci.substring(2), uci = uci, time = 0L, number = number)
        } else {
            StompGameMoveDto(
                fromSquare = uci.substring(0, 2),
                toSquare = uci.substring(2, 4),
                uci = uci,
                time = 0L,
                promotion = uci.getOrNull(4),
                number = number,
            )
        }

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun newGame() =
        Game(
            id = GAME,
            lobby =
                LobbyGame(
                    id = GAME,
                    bet = BigDecimal.ZERO,
                    timeLimit = GameTimeLimit.UNLIMITED,
                    variant = GameVariant.CRAZY_HOUSE,
                    recordable = false,
                    side = GameSideSelection.RANDOM,
                    creatorNickname = "alice",
                    type = GameType.PUBLIC,
                    creator = ALICE,
                ),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.UNLIMITED,
            status = GameStatus.START,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
        )

    private companion object {
        const val GAME = "g1"
        const val CRAZYHOUSE = "crazyhouse"
        const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR/ w KQkq - 0 1"
        const val DEFAULT_GAMES = 20
        const val MAX_PLIES = 60
        const val DROP_PERCENT = 40

        val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        val BOB = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))
    }
}
