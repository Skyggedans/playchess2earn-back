package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import java.math.BigDecimal

/**
 * The ceiling on how far one board can be replayed.
 *
 * Confirming a rematch increments the round on the same lobby row, and until now
 * nothing capped that. An unlimited chain on a staked board is an unmetered
 * channel between two accounts — and it hides inside a single `games` row, which
 * is why every count of "games played" undercounts long sessions.
 */
class GameRematchLimitTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val limits = GameLimitsProperties()

    private fun service(properties: GameLimitsProperties = limits) =
        GameService(
            cacheManager = mock(CacheManager::class.java),
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = mock(GameRepository::class.java),
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(com.playchess2earn.chess.money.MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            fairPlayRefundRepository = mock(com.playchess2earn.chess.money.FairPlayRefundRepository::class.java),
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
            gameLimits = properties,
            antiCheat = AntiCheatProperties(),
        )

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun game(
        round: Int,
        bet: String = "10",
    ) = Game(
        id = "g1",
        lobby =
            LobbyGame(
                id = "g1",
                bet = BigDecimal(bet),
                timeLimit = GameTimeLimit.LIMITED,
                time = 180_000,
                variant = GameVariant.CLASSIC,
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
        status = GameStatus.FINISH,
        currentRoundNumber = round,
        whitePlayerNickname = "u1",
        blackPlayerNickname = "u2",
    )

    private fun offer() = StompGameInteractionDto(interaction = GameInteraction.REMATCH, action = GameAction.OFFER)

    private fun offerRematch(
        game: Game,
        properties: GameLimitsProperties = limits,
    ) = service(properties).rematch(offer(), user(1L), game)

    @Test
    fun `a staked board below the ceiling may still be replayed`() {
        assertThatCode { offerRematch(game(round = limits.maxStakedRounds - 1)) }
            .doesNotThrowAnyException()
    }

    @Test
    @GameRule("GR-ROUND-08")
    fun `a staked board at the ceiling refuses a further rematch`() {
        assertThatThrownBy { offerRematch(game(round = limits.maxStakedRounds)) }
            .isInstanceOf(GameException::class.java)
            .hasMessageContaining("rematch limit")
    }

    @Test
    fun `the refusal happens at the offer, not at the opponent's confirm`() {
        // So the player who asks is the one who hears about it, instead of their
        // opponent's acceptance failing for reasons they cannot see.
        assertThatThrownBy { offerRematch(game(round = limits.maxStakedRounds + 5)) }
            .isInstanceOf(GameException::class.java)
    }

    @Test
    fun `a casual board is never capped`() {
        // The ceiling exists because money moves; two people replaying a free
        // game all evening are nobody's problem.
        assertThatCode { offerRematch(game(round = 500, bet = "0")) }
            .doesNotThrowAnyException()
    }

    @Test
    fun `the cap can be switched off entirely`() {
        assertThatCode {
            offerRematch(game(round = 500), GameLimitsProperties(enabled = false))
        }.doesNotThrowAnyException()
    }

    @Test
    fun `the shipped ceiling is generous but finite`() {
        assertThatCode { GameLimitsProperties() }.doesNotThrowAnyException()

        org.assertj.core.api.Assertions
            .assertThat(GameLimitsProperties().maxStakedRounds)
            .isEqualTo(20)
        org.assertj.core.api.Assertions
            .assertThat(GameLimitsProperties().enabled)
            .isTrue()
    }
}
