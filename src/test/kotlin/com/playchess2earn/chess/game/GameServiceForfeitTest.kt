package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.SettlementSummary
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.GameStakeSettledEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.math.BigDecimal
import java.time.Duration
import java.util.Optional

/**
 * The disconnect grace window expiring settles the game against the player who
 * is still dark — the money-bearing half of the "connection lost" feature, so it
 * is tested for what it settles as much as for when it fires.
 */
class GameServiceForfeitTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java)
    private val fairPlayRefundRepository = mock(FairPlayRefundRepository::class.java)
    private val ratingService = mock(RatingService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOps = mock(ValueOperations::class.java) as ValueOperations<String, Any>
    private val runningGamesService = mock(RunningGamesService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val userService = mock(com.playchess2earn.chess.user.UserService::class.java)
    private val self = mock(GameService::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = gamePresenceService,
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = maintenanceState,
            fairPlayRefundRepository = fairPlayRefundRepository,
            ratingService = ratingService,
            redisTemplate = redisTemplate,
            runningGamesService = runningGamesService,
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

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun lobby(bet: String = "10") =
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
        )

    private fun game(status: GameStatus = GameStatus.PROGRESS) =
        Game(
            id = "g1",
            lobby = lobby(),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = status,
            whitePlayerNickname = "u1",
            blackPlayerNickname = "u2",
        )

    /** cleanUp() and the Redis claim both run on the happy path — keep them from NPEing. */
    private fun stubInfrastructure(claimed: Boolean = true) {
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(redisTemplate.opsForValue()).willReturn(valueOps)
        given(valueOps.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(claimed)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java))))
            .willReturn(StompGameShortDto(id = "g1"))
        given(ratingService.settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString()))
            .willReturn(RatingService.Settlement(whiteDelta = -8, blackDelta = 8, whiteAfter = 1492, blackAfter = 1508))
        given(
            moneyService.settle(
                anyString(),
                nn(any(BigDecimal::class.java)),
                anyLong(),
                anyLong(),
                nn(any()),
            ),
        ).willReturn(SettlementSummary(stake = BigDecimal("10"), rake = BigDecimal("0.50"), settled = true))
    }

    @Test
    @GameRule("GR-PRES-04")
    fun `settles the game against the side whose grace window expired`() {
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))
        stubInfrastructure()

        service.checkDisconnectDeadline("g1")

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(GameStatus.FORFEIT)
        assertThat(saved.value.winnerSide).isEqualTo(GameSide.BLACK)
        assertThat(saved.value.currentSide).isNull()
        assertThat(saved.value.blackPlayerScore).isEqualTo(1)
    }

    @Test
    fun `settles money and rating exactly as a normal loss does`() {
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.BLACK to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))
        stubInfrastructure()

        service.checkDisconnectDeadline("g1")

        verify(moneyService).settle(
            lobbyGameId = "g1",
            stake = BigDecimal("10"),
            whiteUserId = 1L,
            blackUserId = 2L,
            winnerUserId = 1L,
        )

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.stakeAmount).isEqualByComparingTo("10")
        assertThat(saved.value.rakeAmount).isEqualByComparingTo("0.50")
        assertThat(saved.value.settled).isTrue()
        assertThat(saved.value.whiteRatingDelta).isEqualTo(-8)
    }

    @Test
    fun `a round that moved money announces the payout`() {
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.BLACK to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))
        stubInfrastructure()

        service.checkDisconnectDeadline("g1")

        verify(eventPublisher).publishEvent(nn(any(GameStakeSettledEvent::class.java)))
    }

    @Test
    fun `a round settled over an empty escrow announces no payout`() {
        // Enforcement on and nothing held: a round nobody escrowed — one that
        // was already running when staked rematches started escrowing, or a
        // bug. "You won $9.50" would be a claim the ledger contradicts.
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.BLACK to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))
        stubInfrastructure()
        given(
            moneyService.settle(
                anyString(),
                nn(any(BigDecimal::class.java)),
                anyLong(),
                anyLong(),
                nn(any()),
            ),
        ).willReturn(
            SettlementSummary(stake = BigDecimal("10"), rake = BigDecimal("0.50"), settled = false, heldNothing = true),
        )

        service.checkDisconnectDeadline("g1")

        verify(eventPublisher, never()).publishEvent(nn(any(GameStakeSettledEvent::class.java)))
    }

    /** Runs [block] with transaction synchronization on, the way a real forfeit transaction has it. */
    private fun inTransaction(block: () -> Unit) {
        TransactionSynchronizationManager.initSynchronization()

        try {
            block()
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }
    }

    private fun forfeitDue() {
        val expired = System.currentTimeMillis() - 1_000

        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))
        stubInfrastructure()
    }

    @Test
    fun `the grace windows are cleared when the forfeit commits, not before`() {
        // Cleared ahead of the save, a forfeit whose save rolled back (an
        // optimistic-lock conflict, EG-450) had already lost the window that
        // would retry it: the loss waited for the stale-game sweep (EG-456).
        forfeitDue()

        inTransaction {
            service.checkDisconnectDeadline("g1")

            verify(gamePresenceService, never()).clear("g1")

            TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() }

            verify(gamePresenceService).clear("g1")
        }
    }

    @Test
    fun `a forfeit that rolls back keeps the grace window that retries it`() {
        forfeitDue()

        inTransaction {
            service.checkDisconnectDeadline("g1")

            TransactionSynchronizationManager.getSynchronizations().forEach {
                it.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK)
            }

            verify(gamePresenceService, never()).clear("g1")
        }
    }

    @Test
    fun `does nothing while the grace window is still running`() {
        val future = System.currentTimeMillis() + 30_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to future))

        service.checkDisconnectDeadline("g1")

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(gamePresenceService, never()).clear(anyString())
    }

    @Test
    fun `drops an orphaned deadline once the player is back`() {
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(emptyMap())

        service.checkDisconnectDeadline("g1")

        verify(gamePresenceService).clear("g1")
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    @GameRule("GR-PRES-05")
    fun `never overwrites a game that already ended`() {
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(GameStatus.RESIGN)))
        stubInfrastructure()

        service.checkDisconnectDeadline("g1")

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(gamePresenceService).clear("g1")
    }

    @Test
    fun `leaves the game to whichever node claimed it`() {
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to expired))
        stubInfrastructure(claimed = false)

        service.checkDisconnectDeadline("g1")

        verify(gameRepository, never()).findById(anyString())
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `a player at the board can settle the win without waiting for the sweep`() {
        val authentication = mock(Authentication::class.java)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user(1L))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))

        service.claimDisconnectForfeit(authentication, "g1")

        // Delegates to the same settlement the scheduler runs, so every rule is
        // re-checked there rather than duplicated here.
        verify(self).checkDisconnectDeadline("g1")
    }

    @Test
    @GameRule("GR-PRES-06")
    fun `somebody who is not in the game cannot settle it`() {
        val authentication = mock(Authentication::class.java)
        val stranger = User(id = 9L, email = "s@example.com", nickname = "stranger", roles = listOf(UserRole.USER))
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(stranger)
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))

        // An ApiException, not the STOMP-flavoured GameException: this is a REST
        // call, and it has to come back as a 403 rather than a 500.
        assertThatThrownBy { service.claimDisconnectForfeit(authentication, "g1") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("403")

        verify(self, never()).checkDisconnectDeadline(anyString())
    }

    @Test
    fun `forfeits whoever ran out of grace first when both sides are dark`() {
        val now = System.currentTimeMillis()
        given(gamePresenceService.offlineDeadlines("g1"))
            .willReturn(mapOf(GameSide.WHITE to now - 500, GameSide.BLACK to now - 5_000))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))
        stubInfrastructure()

        service.checkDisconnectDeadline("g1")

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.winnerSide).isEqualTo(GameSide.WHITE)
    }

    @Test
    fun `names the disconnect as what ended the game`() {
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.BLACK to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))
        stubInfrastructure()

        service.checkDisconnectDeadline("g1")

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.conclusionReason).isEqualTo(GameConclusionReason.DISCONNECT)
        // Nobody chose it, so nobody is named.
        assertThat(saved.value.concludedBy).isNull()
    }
}
