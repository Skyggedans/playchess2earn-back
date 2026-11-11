package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.lobby.copy
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.GameConcludedEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeast
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import java.math.BigDecimal

/**
 * Post-game analysis — and through it fair-play scoring — hangs off one event
 * fired from the single funnel every terminal save passes through. What it says
 * about a round, and which saves must stay silent, is the contract.
 */
class GameServiceConcludedEventTest {
    private val gameMapper = mock(GameMapper::class.java)
    private val referralPort = mock(ReferralPort::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private val tournamentPort = mock(TournamentPort::class.java)

    private fun game(
        status: GameStatus,
        bet: String = "10",
        variant: GameVariant = GameVariant.CLASSIC,
        round: Int = 1,
    ) = Game(
        id = "g1",
        lobby =
            LobbyGame(
                id = "g1",
                bet = BigDecimal(bet),
                timeLimit = GameTimeLimit.LIMITED,
                time = 180_000,
                variant = variant,
                recordable = true,
                side = GameSideSelection.RANDOM,
                creatorNickname = "u1",
                type = GameType.PUBLIC,
                creator = user(1L),
                whitePlayer = user(1L),
                blackPlayer = user(2L),
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = status,
        currentRoundNumber = round,
        whitePlayerNickname = "u1",
        blackPlayerNickname = "u2",
    )

    private fun serviceWith(publisher: ApplicationEventPublisher) =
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
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = publisher,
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
            referralPort = referralPort,
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = tournamentPort,
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    /** Saves [game] through a fresh publisher and returns only what it announced. */
    private fun announcementsFor(game: Game): List<GameConcludedEvent> {
        val publisher = mock(ApplicationEventPublisher::class.java)

        given(gameMapper.mapToStompDto(nn(any(Game::class.java))))
            .willReturn(mock(StompGameDto::class.java))

        serviceWith(publisher).saveGame(game)

        val published = ArgumentCaptor.forClass(Any::class.java)

        verify(publisher, atLeast(0)).publishEvent(nn(published.capture()))

        return published.allValues.filterIsInstance<GameConcludedEvent>()
    }

    @Test
    fun `every way a game can really end announces the round exactly once`() {
        GameStatus.FINISHED.forEach { status ->
            assertThat(announcementsFor(game(status)))
                .describedAs("status %s", status)
                .hasSize(1)
        }
    }

    @Test
    fun `an arena pairing lost for want of a first move tells the arena who did not come`() {
        // The arena pauses that player (GR-ROUND-12), and it can only pause
        // whom it is told about: the win alone does not say why it was won.
        val forfeit = game(GameStatus.FORFEIT)

        val noShow =
            forfeit.copy(
                lobby = forfeit.lobby.copy(type = GameType.TOURNAMENT),
                winnerSide = GameSide.BLACK,
                conclusionReason = GameConclusionReason.NO_FIRST_MOVE,
            )

        announcementsFor(noShow)

        verify(tournamentPort).recordGameFinished(
            gameId = noShow.id,
            winnerUserId = 2L,
            isVoid = false,
            absentUserId = 1L,
        )
    }

    @Test
    fun `an arena pairing lost over the board names nobody as absent`() {
        val resigned = game(GameStatus.RESIGN)

        val played =
            resigned.copy(
                lobby = resigned.lobby.copy(type = GameType.TOURNAMENT),
                winnerSide = GameSide.BLACK,
                conclusionReason = null,
            )

        announcementsFor(played)

        verify(tournamentPort).recordGameFinished(
            gameId = played.id,
            winnerUserId = 2L,
            isVoid = false,
            absentUserId = null,
        )
    }

    @Test
    fun `a cancelled game is not a game anyone should study`() {
        assertThat(announcementsFor(game(GameStatus.CANCEL))).isEmpty()
    }

    @Test
    fun `a save mid-game announces nothing`() {
        assertThat(announcementsFor(game(GameStatus.PROGRESS))).isEmpty()
    }

    @Test
    fun `the event carries the round that just ended, not the next one`() {
        // A rematch increments currentRoundNumber in a later save, so right here
        // it still names the round being concluded.
        assertThat(announcementsFor(game(GameStatus.FINISH, round = 3)).single().roundNumber)
            .isEqualTo(3)
    }

    @Test
    fun `the stake rides on the event so consumers never reach into lobby`() {
        assertThat(announcementsFor(game(GameStatus.FINISH, bet = "10")).single().staked).isTrue()
    }

    @Test
    fun `a casual game says so, and names its variant`() {
        val event = announcementsFor(game(GameStatus.FINISH, bet = "0")).single()

        assertThat(event.staked).isFalse()
        assertThat(event.variant).isEqualTo(GameVariant.CLASSIC)
        assertThat(event.gameId).isEqualTo("g1")
    }

    @Test
    fun `announcing the round did not displace what a terminal save already credited`() {
        announcementsFor(game(GameStatus.FINISH))

        verify(referralPort).recordPaidGameFinished(1L)
        verify(referralPort).recordPaidGameFinished(2L)
        verify(referralPort, never()).recordPaidGameFinished(3L)
    }
}
