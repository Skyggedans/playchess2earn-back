package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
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
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import java.math.BigDecimal
import java.util.Date

/**
 * Each round keeps what it settled for.
 *
 * The settlement lives on the `games` row while its round is current, and the
 * rematch that opens the next round clears those columns — on the row, where
 * the result card of the new round must not find the last round's money. The
 * round's own record is what stays: a fair-play verdict, a history or a report
 * reading a series round by round has nothing else to read (EG-434).
 */
class GameServiceRoundSettlementTest {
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
            gameRepository =
                mock(GameRepository::class.java).also {
                    // The row's series score, which every save frames (EG-549).
                    given(it.findSeriesScore(anyString())).willReturn(SeriesScoreCounters(0, 0))
                },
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

    private val white = User(id = 1L, email = "u1@example.com", nickname = "u1", roles = listOf(UserRole.USER))
    private val black = User(id = 2L, email = "u2@example.com", nickname = "u2", roles = listOf(UserRole.USER))
    private val settledAt = Date()

    /** A staked board on [round], as the service saves it. */
    private fun board(
        round: Int,
        status: GameStatus,
    ) = Game(
        id = "g1",
        lobby =
            LobbyGame(
                id = "g1",
                bet = BigDecimal("10"),
                timeLimit = GameTimeLimit.LIMITED,
                time = 180_000,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = "u1",
                type = GameType.PUBLIC,
                creator = white,
                whitePlayer = white,
                blackPlayer = black,
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = status,
        currentRoundNumber = round,
        whitePlayerNickname = "u1",
        blackPlayerNickname = "u2",
    )

    private fun settled(game: Game) =
        game.copy(
            winnerSide = GameSide.WHITE,
            stakeAmount = BigDecimal("10.00"),
            rakeAmount = BigDecimal("0.50"),
            settled = true,
            settledAt = settledAt,
        )

    /** The row the service finds for [number] (a fresh one if it has none). */
    private fun existingRound(
        game: Game,
        number: Int,
    ) = GameRound(game = game, number = number, status = game.status).also {
        given(gameRoundRepository.findByGameIdAndNumber("g1", number)).willReturn(it)
    }

    @Test
    @GameRule("GR-SCORE-09")
    fun `a round that settles keeps what it settled for`() {
        val game = settled(board(round = 1, status = GameStatus.RESIGN))
        val round = existingRound(game, 1)

        service.saveGame(game)

        assertThat(round.stakeAmount).isEqualByComparingTo("10.00")
        assertThat(round.rakeAmount).isEqualByComparingTo("0.50")
        assertThat(round.settled).isTrue()
        assertThat(round.settledAt).isEqualTo(settledAt)
    }

    @Test
    fun `the save that opens the next round leaves the last one's record alone`() {
        // The rematch saves the game on round 2 with its settlement cleared;
        // round 1's row is not the current round any more and is not touched.
        val round1 = existingRound(settled(board(round = 1, status = GameStatus.RESIGN)), 1)

        round1.stakeAmount = BigDecimal("10.00")
        round1.settled = true

        existingRound(board(round = 2, status = GameStatus.START), 2)

        service.saveGame(board(round = 2, status = GameStatus.START))

        assertThat(round1.stakeAmount).isEqualByComparingTo("10.00")
        assertThat(round1.settled).isTrue()
    }

    @Test
    fun `a save with nothing settled never clears a round's record`() {
        // A finished board re-saved later (a sweep, a cleared offer) may carry
        // its settlement or not; the round's record, once written, stays.
        val game = board(round = 1, status = GameStatus.RESIGN)
        val round = existingRound(game, 1)

        round.stakeAmount = BigDecimal("10.00")
        round.settled = true
        round.settledAt = settledAt

        service.saveGame(game)

        assertThat(round.stakeAmount).isEqualByComparingTo("10.00")
        assertThat(round.settled).isTrue()
        assertThat(round.settledAt).isEqualTo(settledAt)
    }
}
