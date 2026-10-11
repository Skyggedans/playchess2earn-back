package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.Optional

class GameServiceAbandonTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java)
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)
    private val reputationPort = mock(ReputationPort::class.java)
    private val referralPort = mock(ReferralPort::class.java)
    private val trophyPort = mock(TrophyPort::class.java)
    private val tournamentPort = mock(TournamentPort::class.java)
    private val runningGamesService = mock(RunningGamesService::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = maintenanceState,
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = runningGamesService,
            userService = mock(com.playchess2earn.chess.user.UserService::class.java),
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = self,
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = reputationPort,
            referralPort = referralPort,
            trophyPort = trophyPort,
            tournamentPort = tournamentPort,
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    private fun <T> nn(value: T?): T = value as T

    private fun lobby(bet: BigDecimal = BigDecimal.ZERO) =
        LobbyGame(
            id = "g1",
            bet = bet,
            timeLimit = GameTimeLimit.UNLIMITED,
            variant = GameVariant.CLASSIC,
            recordable = true,
            side = GameSideSelection.RANDOM,
            creatorNickname = "alice",
            type = GameType.PUBLIC,
            creator = mock(User::class.java),
        )

    private fun game(
        status: GameStatus,
        white: String? = null,
        black: String? = null,
        halfMoves: Int = 0,
        bet: BigDecimal = BigDecimal.ZERO,
    ) = Game(
        id = "g1",
        lobby = lobby(bet),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.UNLIMITED,
        status = status,
        whitePlayerNickname = white,
        blackPlayerNickname = black,
        halfMoves = halfMoves,
    ).also {
        // @UpdateTimestamp always fills this in production, and the abandon path
        // reads it to ask how long the game has been silent.
        it.updatedAt = Date.from(Instant.now().minus(Duration.ofHours(30)))
    }

    @Test
    fun abandonsAnInProgressGameAsCancelWithoutCommission() {
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(GameStatus.PROGRESS)))
        // cleanUp() touches these caches / redis — stub so the !! and calls don't NPE.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        val outcome = service.abandonStaleGame("g1")

        assertThat(outcome).isEqualTo(AbandonOutcome.ABANDONED)

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(GameStatus.CANCEL)
        verify(moneyService, never()).chargeCancelPenalty(nn(any(User::class.java)), anyString())
        // No nicknames on the demo game -> nobody is penalized.
        verify(reputationPort, never()).recordLeftGame(anyString(), anyString())
    }

    @Test
    fun penalizesTheSideToMoveWhenAbandoningAStartedGame() {
        // Even half-move count -> white is to move, so white let it go stale.
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(GameStatus.PROGRESS, white = "alice", black = "bob", halfMoves = 4)))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service.abandonStaleGame("g1")

        verify(reputationPort).recordLeftGame("alice", "g1")
    }

    @Test
    fun penalizesBlackWhenItIsBlacksTurn() {
        // Odd half-move count -> black is to move.
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(GameStatus.PROGRESS, white = "alice", black = "bob", halfMoves = 5)))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service.abandonStaleGame("g1")

        verify(reputationPort).recordLeftGame("bob", "g1")
    }

    /**
     * The escrow used to stay reserved forever: the game was cancelled, nobody
     * won, and two players' money sat held against a game that would never
     * finish. It is also the promise the maintenance wall makes out loud.
     */
    @Test
    fun refundsBothStakesWhenVoidingTheGame() {
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(GameStatus.PROGRESS)))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service.abandonStaleGame("g1")

        // Keyed on the LOBBY id, which is what the reserve was taken against.
        verify(moneyService).cancelReserve("g1")
    }

    @Test
    fun refundsNothingForAGameThatIsAlreadyOver() {
        val terminal = mock(Game::class.java)
        given(terminal.status).willReturn(GameStatus.DRAW)
        given(gameRepository.findById("g1")).willReturn(Optional.of(terminal))

        service.abandonStaleGame("g1")

        // A finished game already settled; releasing its escrow again would be
        // refunding a pot that has been paid out.
        verify(moneyService, never()).cancelReserve(anyString())
    }

    /**
     * A 25-hour outage makes every live game look stale, and the side that
     * happens to be on move did not walk away — they had nowhere to move to.
     * Docking their reputation would blame players for our own downtime.
     */
    @Test
    @GameRule("GR-PRES-07")
    fun doesNotBlameAPlayerForAnOutage() {
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(GameStatus.PROGRESS, white = "alice", black = "bob", halfMoves = 4)))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(maintenanceState.wasDownBetween(nn(any()), nn(any()))).willReturn(true)

        service.abandonStaleGame("g1")

        verify(reputationPort, never()).recordLeftGame(anyString(), anyString())
        // The refund is unconditional: the game is void either way.
        verify(moneyService).cancelReserve("g1")
    }

    /**
     * The verdict must be reached from the idle time BEFORE the save. In
     * production `saveGame` merges the CANCEL copy onto the very instance the
     * sweep loaded and the flush regenerates its `@UpdateTimestamp`, so a
     * verdict computed afterwards asks "was the platform down between now and
     * now?" -- never -- and the outage exemption is dead. The stub below does
     * what the merge does.
     */
    @Test
    fun judgesTheIdleWindowThatEndedBeforeTheSave() {
        val idleSince = Instant.now().minus(Duration.ofHours(30))
        val loaded = game(GameStatus.PROGRESS, white = "alice", black = "bob", halfMoves = 4)

        given(gameRepository.findById("g1")).willReturn(Optional.of(loaded))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willAnswer {
            loaded.updatedAt = Date()

            mock(StompGameDto::class.java)
        }
        given(maintenanceState.wasDownBetween(nn(any()), nn(any()))).willReturn(true)

        service.abandonStaleGame("g1")

        val from = ArgumentCaptor.forClass(Instant::class.java)
        verify(maintenanceState).wasDownBetween(nn(from.capture()), nn(any()))
        assertThat(from.value).isBefore(idleSince.plusSeconds(60))
        verify(reputationPort, never()).recordLeftGame(anyString(), anyString())
    }

    /** A history we cannot read must not become a blame we cannot justify. */
    @Test
    fun doesNotBlameAPlayerWhenTheHistoryCannotBeRead() {
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(GameStatus.PROGRESS, white = "alice", black = "bob", halfMoves = 4)))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(maintenanceState.wasDownBetween(nn(any()), nn(any())))
            .willThrow(RuntimeException("window table unreachable"))

        service.abandonStaleGame("g1")

        verify(reputationPort, never()).recordLeftGame(anyString(), anyString())
    }

    @Test
    fun skipsAnAlreadyTerminalGame() {
        val terminal = mock(Game::class.java)
        given(terminal.status).willReturn(GameStatus.DRAW)
        given(gameRepository.findById("g1")).willReturn(Optional.of(terminal))

        val outcome = service.abandonStaleGame("g1")

        assertThat(outcome).isEqualTo(AbandonOutcome.SKIPPED)
        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(runningGamesService, never()).refreshAfterCommit(nn(any(Game::class.java)))
    }

    @Test
    fun anAbandonedGameLeavesBothPlayersRunningGames() {
        // Voided, the game is no longer running, and both players are told
        // once the void commits (EG-517). It used to stay in their lists
        // until something else they played changed.
        val stale = game(GameStatus.PROGRESS, white = "alice", black = "bob", halfMoves = 4)
        given(gameRepository.findById("g1")).willReturn(Optional.of(stale))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service.abandonStaleGame("g1")

        verify(runningGamesService).refreshAfterCommit(stale)
    }

    @Test
    fun batchAbandonsStaleIdsAndTalliesOutcomes() {
        given(gameRepository.findStaleInProgressIds(nn(any()), nn(any(Date::class.java))))
            .willReturn(listOf("a", "b", "c"))
        given(self.abandonStaleGame("a")).willReturn(AbandonOutcome.ABANDONED)
        given(self.abandonStaleGame("b")).willReturn(AbandonOutcome.SKIPPED)
        given(self.abandonStaleGame("c")).willThrow(RuntimeException("boom"))

        val summary = service.abandonStaleGames(Duration.ofHours(24))

        assertThat(summary).isEqualTo(AbandonSummary(abandoned = 1, skipped = 1, failed = 1))
    }

    @Test
    fun batchQueriesInProgressStatusesWithComputedThreshold() {
        given(gameRepository.findStaleInProgressIds(nn(any()), nn(any(Date::class.java))))
            .willReturn(emptyList())
        val before = Date.from(Instant.now().minus(Duration.ofHours(24)))

        service.abandonStaleGames(Duration.ofHours(24))

        @Suppress("UNCHECKED_CAST")
        val statuses = ArgumentCaptor.forClass(List::class.java) as ArgumentCaptor<List<GameStatus>>
        val threshold = ArgumentCaptor.forClass(Date::class.java)
        verify(gameRepository).findStaleInProgressIds(nn(statuses.capture()), nn(threshold.capture()))
        // only isInProgress statuses are queried
        assertThat(statuses.value).allMatch { it.isInProgress }
        // threshold ~ now - 24h (allow a few seconds of drift)
        assertThat(threshold.value.time).isBetween(before.time - 5000, before.time + 5000)
    }

    @Test
    fun stampsTheRefundOnAVoidedGame() {
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(GameStatus.PROGRESS, bet = BigDecimal("10"))))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(moneyService.cancelReserve(anyString())).willReturn(true)

        service.abandonStaleGame("g1")

        // The voided game has to be able to state its own refund: the result
        // screen's payout breakdown bails out entirely on a null stake.
        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.stakeAmount).isEqualByComparingTo("10")
        assertThat(saved.value.rakeAmount).isEqualByComparingTo("0")
        assertThat(saved.value.settled).isTrue()
        assertThat(saved.value.settledAt).isNotNull()
    }

    @Test
    fun refundsBeforePublishingTheFrameThatStatesIt() {
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(GameStatus.PROGRESS, bet = BigDecimal("10"))))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service.abandonStaleGame("g1")

        val order = inOrder(moneyService, self)
        order.verify(moneyService).cancelReserve("g1")
        order.verify(self).saveGame(nn(any(Game::class.java)))
    }
}
