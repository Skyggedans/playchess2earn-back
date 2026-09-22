package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.security.core.Authentication
import java.math.BigDecimal

/**
 * The snapshot a SUBSCRIBE gets names the position the round started from.
 *
 * A board built from the variant alone starts where the variant says — for
 * Chess960, a back rank of its own — while the round is played on the one
 * the server drew. A client joining mid-round (a reconnect, a late
 * spectator) sees the current position and the move list, and without the
 * start could not replay one ply of it: every frame after was a desync.
 */
class GameServiceSnapshotTest {
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val self = mock(GameService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val service =
        GameService(
            cacheManager = mock(CacheManager::class.java),
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = mock(GameRepository::class.java),
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = gameRoundRepository,
            lichessMapper = object : LichessMapper() {},
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            fairPlayRefundRepository = mock(FairPlayRefundRepository::class.java),
            ratingService = mock(RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = mock(UserService::class.java),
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

    private fun snapshot(
        fen: String,
        halfMoves: Int,
        round: Int = 1,
    ) = StompGameDto(id = GAME, fen = fen, halfMoves = halfMoves, currentRoundNumber = round)

    /** The round row, as syncCurrentRound wrote it when the round opened. */
    private fun round(
        number: Int,
        startFen: String?,
    ): GameRound {
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal.ZERO,
                        timeLimit = GameTimeLimit.UNLIMITED,
                        variant = GameVariant.CHESS_960,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = mock(User::class.java),
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.UNLIMITED,
                status = GameStatus.PROGRESS,
            )

        return GameRound(gameId = GAME, number = number, game = game, status = GameStatus.PROGRESS).also { it.startFen = startFen }
    }

    private fun published(): StompGameDto {
        val events = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture())

        return events.allValues
            .filterIsInstance<StompSendEvent>()
            .single { it.destination == "/topic/game/$GAME" }
            .payload as StompGameDto
    }

    @Test
    @GameRule("GR-FRAME-10")
    fun `a mid-round snapshot names the position the round started from`() {
        given(self.getGame(GAME)).willReturn(snapshot(fen = AFTER_E4_E5, halfMoves = 2, round = 2))
        given(gameRoundRepository.findByGameIdAndNumber(GAME, 2)).willReturn(round(2, START_960))

        service.publishGameState(GAME)

        val frame = published()
        assertThat(frame.startFen).isEqualTo(START_960)
        assertThat(frame.fen).isEqualTo(AFTER_E4_E5)
    }

    @Test
    fun `a round-start snapshot is its own start position, and looks nothing up`() {
        given(self.getGame(GAME)).willReturn(snapshot(fen = START_960, halfMoves = 0))

        service.publishGameState(GAME)

        assertThat(published().startFen).isEqualTo(START_960)
        verifyNoInteractions(gameRoundRepository)
    }

    @Test
    fun `a round that recorded no start position names none`() {
        // Rounds from before startFen was written: the client falls back to the
        // variant's own start, as it always did.
        given(self.getGame(GAME)).willReturn(snapshot(fen = AFTER_E4_E5, halfMoves = 2))
        given(gameRoundRepository.findByGameIdAndNumber(GAME, 1)).willReturn(round(1, startFen = null))

        service.publishGameState(GAME)

        assertThat(published().startFen).isNull()
    }

    private companion object {
        const val GAME = "g1"
        const val START_960 = "bbqnnrkr/pppppppp/8/8/8/8/PPPPPPPP/BBQNNRKR w KQkq - 0 1"
        const val AFTER_E4_E5 = "bbqnnrkr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/BBQNNRKR w KQkq - 0 2"
    }
}
