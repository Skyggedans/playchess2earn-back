package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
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
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import java.math.BigDecimal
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

    private fun player(nickname: String) =
        mock(User::class.java).also {
            given(it.nickname).willReturn(nickname)
        }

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
    private fun game(plies: List<Ply> = emptyList()) =
        board(plies).let { game ->
            game.copy(
                allMoves =
                    plies.mapIndexed { index, ply ->
                        GameMove(
                            gameId = "g1",
                            roundNumber = 1,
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

    private fun board(plies: List<Ply>) =
        Game(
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
            status = GameStatus.PROGRESS,
            sans = plies.joinToString(" ") { it.san }.ifEmpty { null },
            halfMoves = plies.size,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
        )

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
