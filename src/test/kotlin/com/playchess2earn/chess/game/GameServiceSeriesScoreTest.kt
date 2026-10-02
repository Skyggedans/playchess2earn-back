package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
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
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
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

/**
 * The series score is one win per decisive round, however the round was won.
 *
 * The timeout and forfeit paths chained the increment with `.let {}` and
 * counted; resignation and checkmate computed it inside an `.also {}` and threw
 * the copy away — so the result card of a casual game read 0 – 0 after every
 * mate.
 */
class GameServiceSeriesScoreTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val userService = mock(UserService::class.java)
    private val gameMapper = mock(GameMapper::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = gamePresenceService,
            gameRoundRepository = gameRoundRepository,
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

    private fun player(nickname: String) =
        mock(User::class.java).also {
            given(it.nickname).willReturn(nickname)
        }

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    /** A ply as the row keeps it: from, to, piece, SAN. */
    private data class Ply(
        val from: String,
        val to: String,
        val piece: Char,
        val san: String,
    )

    /** 1.f3 e5 2.g4 — black mates next with Qh4#. */
    private val foolsMate =
        listOf(
            Ply("f2", "f3", 'P', "f3"),
            Ply("e7", "e5", 'P', "e5"),
            Ply("g2", "g4", 'P', "g4"),
        )

    /** A live casual board: alice is white, bob is black, [plies] already played. */
    private fun game(
        plies: List<Ply> = emptyList(),
        round: Int = 1,
        white: User = alice,
        black: User = bob,
    ) = board(plies, round, white, black).let { game ->
            game.copy(
                allMoves =
                    plies.mapIndexed { index, ply ->
                        GameMove(
                            gameId = "g1",
                            roundNumber = round,
                            number = index + 1,
                            game = game,
                            fromSquare = ply.from,
                            toSquare = ply.to,
                            piece = ply.piece,
                            san = ply.san,
                            uci = ply.from + ply.to,
                            side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                            time = 0L,
                            whitePlayerTime = 0,
                            blackPlayerTime = 0,
                        )
                    },
            )
        }

    private fun board(
        plies: List<Ply>,
        round: Int,
        white: User,
        black: User,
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
                creator = alice,
                whitePlayer = white,
                blackPlayer = black,
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.UNLIMITED,
        status = GameStatus.PROGRESS,
        sans = plies.joinToString(" ") { it.san }.ifEmpty { null },
        halfMoves = plies.size,
        currentRoundNumber = round,
        whitePlayerNickname = white.nickname,
        blackPlayerNickname = black.nickname,
    )

    /** An earlier round of the series as its row keeps it. */
    private fun played(
        game: Game,
        number: Int,
        status: GameStatus,
        winner: GameSide?,
        white: User,
        black: User,
    ) = GameRound(game = game, number = number, status = status).also {
        it.winnerSide = winner
        it.whitePlayerId = white.id
        it.blackPlayerId = black.id
        it.whitePlayerNickname = white.nickname
        it.blackPlayerNickname = black.nickname
    }

    private fun rounds(vararg rounds: GameRound) {
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc("g1")).willReturn(rounds.toList())
    }

    private fun stubInfrastructure(
        actor: User,
        game: Game,
    ) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(actor)
        given(gameRepository.findById("g1")).willReturn(Optional.of(game))
        // cleanUp() and the lichess replay touch these; an empty cache means the
        // position is rebuilt from the game's own SAN list.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
    }

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    @Test
    fun `a resignation credits the opponent with the round`() {
        stubInfrastructure(player("alice"), game())

        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.RESIGN),
        )

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.RESIGN)
        assertThat(saved.blackPlayerScore).isEqualTo(1)
        assertThat(saved.whitePlayerScore).isEqualTo(0)
    }

    @Test
    @GameRule("GR-SCORE-01")
    fun `a decisive round credits one win to the player who won it, whichever colour they had`() {
        // Round 2, the colours swapped (EG-501): bob white, alice black. Alice
        // won round 1 as white; bob resigns round 2, and alice has two. The
        // row's counters say something else — they are a cache, recounted
        // from the rounds, never added to (EG-445).
        val board = game(round = 2, white = bob, black = alice).copy(whitePlayerScore = 5, blackPlayerScore = 0)

        stubInfrastructure(player("bob"), board)
        rounds(played(board, 1, GameStatus.RESIGN, GameSide.WHITE, white = alice, black = bob))

        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.RESIGN),
        )

        val saved = savedGame()
        assertThat(saved.whitePlayerScore).isEqualTo(0)
        assertThat(saved.blackPlayerScore).isEqualTo(2)
    }

    @Test
    @GameRule("GR-SCORE-10")
    fun `a draw credits neither side`() {
        // Round 1 drawn, round 2 drawn by agreement: nil–nil.
        val board =
            game(round = 2).copy(status = GameStatus.OFFER_DRAW, offerNickname = "bob", whitePlayerScore = 1, blackPlayerScore = 1)

        stubInfrastructure(player("alice"), board)
        rounds(played(board, 1, GameStatus.DRAW, null, white = alice, black = bob))

        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.DRAW),
        )

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.DRAW)
        assertThat(saved.whitePlayerScore).isEqualTo(0)
        assertThat(saved.blackPlayerScore).isEqualTo(0)
    }

    @Test
    fun `a voided round credits nobody`() {
        // An abort before both sides have moved: CANCEL is no conclusion.
        val board = game(round = 2).copy(status = GameStatus.START, whitePlayerScore = 1, blackPlayerScore = 0)

        stubInfrastructure(player("alice"), board)
        rounds(played(board, 1, GameStatus.RESIGN, GameSide.WHITE, white = alice, black = bob))

        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.CANCEL_GAME),
        )

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.CANCEL)
        assertThat(saved.whitePlayerScore).isEqualTo(1)
        assertThat(saved.blackPlayerScore).isEqualTo(0)
    }

    @Test
    fun `a forfeit is a win for the opponent`() {
        // Both sides have moved; white's grace window ran out.
        val board = game(plies = foolsMate.take(2))

        stubInfrastructure(player("alice"), board)
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to 1L))

        @Suppress("UNCHECKED_CAST")
        val values = mock(ValueOperations::class.java) as ValueOperations<String, Any>

        given(redisTemplate.opsForValue()).willReturn(values)
        given(values.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(true)
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(StompGameShortDto(id = "g1"))

        service.checkDisconnectDeadline("g1")

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.FORFEIT)
        assertThat(saved.blackPlayerScore).isEqualTo(1)
        assertThat(saved.whitePlayerScore).isEqualTo(0)
    }

    @Test
    fun `a checkmate credits the side that delivered it`() {
        // 1.f3 e5 2.g4 — and black mates with Qh4#.
        stubInfrastructure(player("bob"), game(plies = foolsMate))

        service.persistMove(
            authentication,
            "g1",
            StompGameMoveDto(fromSquare = "d8", toSquare = "h4", uci = "d8h4", time = 0L, number = 4),
        )

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.FINISH)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.CHECKMATE)
        assertThat(saved.blackPlayerScore).isEqualTo(1)
        assertThat(saved.whitePlayerScore).isEqualTo(0)
    }
}
