package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import java.math.BigDecimal
import java.util.Optional

/**
 * Every round keeps who sat white and who sat black in it (EG-501).
 *
 * A rematch swaps the colours for the next round, so the game's seats say who
 * sits where now and nothing about a round already played. The round's row is
 * written with the seats it is played in, and keeps them: everything that
 * reads a past round — a refund, a rating restore, fair-play scoring, the
 * analysis, a PGN — reads them there.
 */
class GameServiceRoundSeatsTest {
    private val gameRepository =
        mock(GameRepository::class.java).also {
            // The row's series score, which every save frames (EG-549).
            given(it.findSeriesScore(anyString())).willReturn(SeriesScoreCounters(0, 0))
        }
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val gameMapper =
        mock(GameMapper::class.java).also {
            given(it.mapToStompDto(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        }

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val service =
        GameService(
            cacheManager = mock(CacheManager::class.java),
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = gameRoundRepository,
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(com.playchess2earn.chess.money.MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = mock(com.playchess2earn.chess.user.UserService::class.java),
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

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    /** Alice white, Bob black, on [round]. */
    private fun board(round: Int = 1) =
        Game(
            id = "g1",
            lobby =
                LobbyGame(
                    id = "g1",
                    bet = BigDecimal.ZERO,
                    timeLimit = GameTimeLimit.LIMITED,
                    time = 180_000,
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
            timeLimit = GameTimeLimit.LIMITED,
            status = GameStatus.START,
            currentRoundNumber = round,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
        )

    private fun savedRound(): GameRound {
        val saved = ArgumentCaptor.forClass(GameRound::class.java)

        verify(gameRoundRepository).save(nn(saved.capture()))

        return saved.value
    }

    @Test
    fun `a new round is written with the seats it is played in`() {
        service.saveGame(board())

        val round = savedRound()

        assertThat(round.whitePlayerId).isEqualTo(1L)
        assertThat(round.blackPlayerId).isEqualTo(2L)
        assertThat(round.whitePlayerNickname).isEqualTo("alice")
        assertThat(round.blackPlayerNickname).isEqualTo("bob")
    }

    @Test
    fun `a round written without seats gets them on its next save`() {
        // An older build, still running beside this one during a deploy, wrote
        // the row before the columns meant anything to it.
        val game = board()
        val round = GameRound(game = game, number = 1, status = GameStatus.START)

        given(gameRoundRepository.findByGameIdAndNumber("g1", 1)).willReturn(round)

        service.saveGame(game)

        assertThat(round.whitePlayerId).isEqualTo(1L)
        assertThat(round.blackPlayerId).isEqualTo(2L)
        assertThat(round.whitePlayerNickname).isEqualTo("alice")
        assertThat(round.blackPlayerNickname).isEqualTo("bob")
    }

    @Test
    fun `a round's seats are written once`() {
        val game = board()
        val round =
            GameRound(game = game, number = 1, status = GameStatus.START).also {
                it.whitePlayerId = 2L
                it.blackPlayerId = 1L
                it.whitePlayerNickname = "bob"
                it.blackPlayerNickname = "alice"
            }

        given(gameRoundRepository.findByGameIdAndNumber("g1", 1)).willReturn(round)

        service.saveGame(game)

        assertThat(round.whitePlayerId).isEqualTo(2L)
        assertThat(round.whitePlayerNickname).isEqualTo("bob")
    }

    @Test
    fun `each round is listed under the players who sat in it`() {
        // The series is on round 2 with the colours swapped; round 1 was played
        // the other way round, and a row from before the columns has none.
        val game = board(round = 2).copy(whitePlayerNickname = "bob", blackPlayerNickname = "alice")
        val round1 =
            GameRound(game = game, number = 1, status = GameStatus.RESIGN).also {
                it.whitePlayerNickname = "alice"
                it.blackPlayerNickname = "bob"
            }
        val round2 = GameRound(game = game, number = 2, status = GameStatus.START)

        given(gameRepository.findById("g1")).willReturn(Optional.of(game))
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc("g1")).willReturn(listOf(round1, round2))

        val rounds = service.getRounds("g1")

        assertThat(rounds.map { it.whitePlayerNickname }).containsExactly("alice", "bob")
        assertThat(rounds.map { it.blackPlayerNickname }).containsExactly("bob", "alice")
    }

    @Test
    fun `a round a fair-play verdict annulled says so in the list`() {
        val game = board(round = 2)
        val round1 = GameRound(game = game, number = 1, status = GameStatus.RESIGN).also { it.annulledByCaseId = 31L }
        val round2 = GameRound(game = game, number = 2, status = GameStatus.START)

        given(gameRepository.findById("g1")).willReturn(Optional.of(game))
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc("g1")).willReturn(listOf(round1, round2))

        assertThat(service.getRounds("g1").map { it.annulled }).containsExactly(true, false)
    }
}
