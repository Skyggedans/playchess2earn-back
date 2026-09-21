package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import java.math.BigDecimal
import java.util.Optional

/**
 * What a round says about itself on the wire.
 *
 * The post-game analysis lets a player pick an earlier round of a rematch
 * series; without the round's own ending it labelled every round with the
 * game's current one — "Draw" over "A K ran out of time".
 */
class GameServiceRoundsTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)

    private val service =
        GameService(
            cacheManager = mock(CacheManager::class.java),
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = gameRoundRepository,
            lichessMapper = object : LichessMapper() {},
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
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    private fun game() =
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
                    creatorNickname = "u1",
                    type = GameType.PUBLIC,
                    creator = mock(User::class.java),
                ),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            // The series ended on time in round 2...
            status = GameStatus.TIMEOUT,
            conclusionReason = GameConclusionReason.TIMEOUT,
            currentRoundNumber = 2,
            whitePlayerNickname = "u1",
            blackPlayerNickname = "u2",
        )

    @Test
    @GameRule("GR-ROUND-06")
    fun `each round carries its own ending`() {
        val game = game()

        // ...but round 1 was a draw the players agreed to.
        val round1 =
            GameRound(game = game, number = 1, status = GameStatus.DRAW).also {
                it.conclusionReason = GameConclusionReason.AGREEMENT
                it.concludedBy = "u2"
            }
        val round2 =
            GameRound(game = game, number = 2, status = GameStatus.TIMEOUT).also {
                it.winnerSide = GameSide.BLACK
                it.conclusionReason = GameConclusionReason.TIMEOUT
            }

        given(gameRepository.findById("g1")).willReturn(Optional.of(game))
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc("g1")).willReturn(listOf(round1, round2))

        val rounds = service.getRounds("g1")

        assertThat(rounds.map { it.conclusionReason })
            .containsExactly(GameConclusionReason.AGREEMENT, GameConclusionReason.TIMEOUT)
        assertThat(rounds.map { it.concludedBy }).containsExactly("u2", null)
    }
}
