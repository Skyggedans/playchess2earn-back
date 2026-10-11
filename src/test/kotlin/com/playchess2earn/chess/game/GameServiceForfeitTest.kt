package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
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
import org.mockito.ArgumentMatchers.eq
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
 *
 * Once both sides have moved it is a forfeit, a loss like any other. Before
 * that nothing was played, and the round is voided against the player who left
 * instead, as a first move never made is (EG-492).
 */
class GameServiceForfeitTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val reputationPort = mock(ReputationPort::class.java)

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
            ratingService = ratingService,
            redisTemplate = redisTemplate,
            runningGamesService = runningGamesService,
            userService = userService,
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = self,
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = reputationPort,
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun lobby(
        bet: String = "10",
        type: GameType = GameType.PUBLIC,
    ) = LobbyGame(
        id = "g1",
        bet = BigDecimal(bet),
        timeLimit = GameTimeLimit.LIMITED,
        time = 180_000,
        variant = GameVariant.CLASSIC,
        recordable = true,
        side = GameSideSelection.RANDOM,
        creatorNickname = "u1",
        type = type,
        creator = user(1L),
        whitePlayer = user(1L),
        blackPlayer = user(2L),
    )

    /** A staked board with [plies] of 1.e4 e5 played: both sides have moved, by default. */
    private fun game(
        status: GameStatus = GameStatus.PROGRESS,
        plies: Int = 2,
        type: GameType = GameType.PUBLIC,
    ): Game {
        val game =
            Game(
                id = "g1",
                lobby = lobby(bet = if (type == GameType.TOURNAMENT) "0" else "10", type = type),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                whitePlayerNickname = "u1",
                blackPlayerNickname = "u2",
            )

        return game.copy(
            allMoves =
                listOf("e2" to "e4", "e7" to "e5").take(plies).mapIndexed { index, (from, to) ->
                    GameMove(
                        gameId = "g1",
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = from,
                        toSquare = to,
                        piece = 'P',
                        san = to,
                        uci = from + to,
                        side = if (index == 0) GameSide.WHITE else GameSide.BLACK,
                        time = 0L,
                        whitePlayerTime = 180_000,
                        blackPlayerTime = 180_000,
                    )
                },
        )
    }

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

            // The commit as Spring runs it: after-commit, then completion.
            TransactionSynchronizationManager.getSynchronizations().forEach {
                it.afterCommit()
                it.afterCompletion(TransactionSynchronization.STATUS_COMMITTED)
            }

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

    // ---- the sweep's claim (EG-504) -----------------------------------------------

    @Test
    fun `the disconnect sweep claims a board for five seconds, not fifteen`() {
        forfeitDue()

        inTransaction { service.checkDisconnectDeadline("g1") }

        verify(valueOps).setIfAbsent("disconnect_check_lock::g1", "1", Duration.ofSeconds(5))
    }

    @Test
    fun `a forfeit that rolled back lets its claim go, so the next tick on any replica retries it`() {
        // A move committed first (an optimistic-lock clash) or the money
        // failed: the claim used to stand for its whole TTL, putting the
        // forfeit off by as long on every replica.
        forfeitDue()
        given(self.saveGame(nn(any(Game::class.java)))).willThrow(IllegalStateException("games row moved"))

        inTransaction {
            assertThatThrownBy { service.checkDisconnectDeadline("g1") }.isInstanceOf(IllegalStateException::class.java)

            complete(TransactionSynchronization.STATUS_ROLLED_BACK)
        }

        verify(redisTemplate).delete("disconnect_check_lock::g1")
    }

    @Test
    fun `a forfeit that committed keeps its claim until the windows it settled are cleared`() {
        forfeitDue()

        inTransaction {
            service.checkDisconnectDeadline("g1")

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        verify(self).saveGame(nn(any(Game::class.java)))
        verify(redisTemplate, never()).delete("disconnect_check_lock::g1")
    }

    // ---- the last look before the forfeit (EG-504) -----------------------------------

    @Test
    fun `a player connected again by the time the window is judged keeps the game`() {
        // A "came online" lost in a race, or a window armed while the player
        // still had a session: whatever armed it, a connected player is not
        // forfeited.
        forfeitDue()
        given(gamePresenceService.cameBack(nn(any(Game::class.java)), nn(eq(GameSide.WHITE)))).willReturn(true)

        service.checkDisconnectDeadline("g1")

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(redisTemplate).delete("disconnect_check_lock::g1")
    }

    @Test
    fun `the last look is taken under the claim, for the side whose window ran out`() {
        forfeitDue()

        service.checkDisconnectDeadline("g1")

        verify(gamePresenceService).cameBack(nn(any(Game::class.java)), nn(eq(GameSide.WHITE)))
        verify(self).saveGame(nn(any(Game::class.java)))
    }

    /** What the transaction manager does once the sweep's transaction has ended. */
    private fun complete(status: Int) {
        TransactionSynchronizationManager.getSynchronizations().forEach {
            if (status == TransactionSynchronization.STATUS_COMMITTED) it.afterCommit()
            it.afterCompletion(status)
        }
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
    fun `behind the wall a window put back forfeits nothing, and the sweep comes back for it`() {
        // The presence service puts a window back by the time the wall was up
        // (EG-505): the index said due, the window says not yet.
        val later = System.currentTimeMillis() + 15_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to later))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))
        stubInfrastructure()

        service.checkDisconnectDeadline("g1")

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(moneyService, never()).settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), nn(any()))
        verify(gamePresenceService).sweepAgainAt("g1", later)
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
    @GameRule("GR-PRES-11")
    fun `a player gone before the first moves voids the round, and pays for it`() {
        // 1.e4, and black's session drops before black has moved. A forfeit
        // would pay white a game nobody played; it is a void now, charged to
        // the player who left.
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.BLACK to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(plies = 1)))
        stubInfrastructure()
        given(moneyService.cancelReserve("g1")).willReturn(true)

        service.checkDisconnectDeadline("g1")

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(GameStatus.CANCEL)
        assertThat(saved.value.conclusionReason).isEqualTo(GameConclusionReason.DISCONNECT)
        assertThat(saved.value.concludedBy).isEqualTo("u2")
        assertThat(saved.value.winnerSide).isNull()
        assertThat(saved.value.whitePlayerScore + saved.value.blackPlayerScore).isZero()
        assertThat(saved.value.settled).isTrue()

        val charged = ArgumentCaptor.forClass(User::class.java)
        verify(moneyService).cancelReserve("g1")
        verify(moneyService).chargeCancelPenalty(nn(charged.capture()), nn(eq("g1")))
        assertThat(charged.allValues.map { it.id }).containsExactly(2L)
        verify(moneyService, never()).settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), nn(any()))
        verify(ratingService, never()).settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString())
        verify(reputationPort).recordLeftGame("u2", "g1")
    }

    @Test
    fun `a player gone before the first moves pays for it even when a wall was up meanwhile`() {
        // The grace window stands still behind the wall (EG-505): a deadline
        // that has still run out had the whole window outside it. EG-492's
        // exemption for a window that merely touched an outage is gone.
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.BLACK to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(plies = 1)))
        stubInfrastructure()
        given(maintenanceState.wasDownBetween(nn(any()), nn(any()))).willReturn(true)

        service.checkDisconnectDeadline("g1")

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(GameStatus.CANCEL)
        assertThat(saved.value.concludedBy).isEqualTo("u2")
        verify(moneyService).chargeCancelPenalty(nn(any(User::class.java)), anyString())
        verify(reputationPort).recordLeftGame("u2", "g1")
    }

    @Test
    fun `white gone before moving at all is white's to pay for`() {
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(GameStatus.START, plies = 0)))
        stubInfrastructure()

        service.checkDisconnectDeadline("g1")

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(GameStatus.CANCEL)
        assertThat(saved.value.concludedBy).isEqualTo("u1")
        verify(reputationPort).recordLeftGame("u1", "g1")
    }

    @Test
    fun `on an arena board a player gone before the first moves loses the pairing, unrated`() {
        val expired = System.currentTimeMillis() - 1_000
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.BLACK to expired))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(plies = 1, type = GameType.TOURNAMENT)))
        stubInfrastructure()

        service.checkDisconnectDeadline("g1")

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(GameStatus.FORFEIT)
        assertThat(saved.value.winnerSide).isEqualTo(GameSide.WHITE)
        assertThat(saved.value.conclusionReason).isEqualTo(GameConclusionReason.DISCONNECT)
        verify(ratingService, never()).settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString())
        verify(moneyService, never()).cancelReserve(anyString())
        verify(moneyService, never()).chargeCancelPenalty(nn(any(User::class.java)), anyString())
        verify(reputationPort).recordLeftGame("u2", "g1")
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
