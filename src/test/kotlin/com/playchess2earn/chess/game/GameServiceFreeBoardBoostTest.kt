package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.BalanceTransaction
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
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
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Optional

/**
 * A boost on a free board is the house's once the game is played (EG-684).
 *
 * The creator of a waiting game can boost it up the list, and the boost is
 * escrowed against the game: refunded in full if the game is cancelled, aborted
 * or voided, taken as a house fee if it is played. Only the second half was
 * missing for a game with no stake. The one settlement of a played game sat
 * behind the rating guard, and a free board off the lobby is not rated, so the
 * boost was neither taken nor refunded: it stayed in the creator's pending
 * balance for good.
 *
 * GameService's own resignation, over the real [MoneyService] on an in-memory
 * ledger, so what is asserted is money that moved and not a call that was made.
 */
class GameServiceFreeBoardBoostTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val userBalanceRepository = mock(UserBalanceRepository::class.java)
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val balances = mutableMapOf<Long, UserBalance>()
    private val ledger = mutableListOf<BalanceTransaction>()

    private val money =
        MoneyService(
            userBalanceRepository,
            balanceTransactionRepository,
            MoneyProperties(enforce = true),
        )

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
            moneyService = money,
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            ratingService = ratingService,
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

    @BeforeEach
    fun stubInfrastructure() {
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(gameRepository.findById(GAME)).willReturn(Optional.of(freeBoard()))

        given(userBalanceRepository.findByUserIdAndCurrency(anyLong(), nn(eq("USD"))))
            .willAnswer { balances[it.getArgument<Long>(0)] }
        given(userBalanceRepository.saveAndFlush(nn(any(UserBalance::class.java))))
            .willAnswer { it.getArgument<UserBalance>(0).also { row -> balances[row.user.id!!] = row } }
        given(balanceTransactionRepository.save(nn(any(BalanceTransaction::class.java))))
            .willAnswer { it.getArgument<BalanceTransaction>(0).also { row -> ledger.add(row) } }
        given(balanceTransactionRepository.findAllByReferenceTypeAndReferenceId(nn(anyString()), nn(anyString())))
            .willAnswer { call ->
                ledger.filter { it.referenceType == call.getArgument<String>(0) && it.referenceId == call.getArgument<String>(1) }
            }

        balances[alice.id!!] = UserBalance(id = 1L, user = alice, availableAmount = BigDecimal("100"))
        balances[bob.id!!] = UserBalance(id = 2L, user = bob, availableAmount = BigDecimal("100"))
    }

    @Test
    fun `a free board's boost is taken as a house fee once the game is played`() {
        boost(BigDecimal("5"))

        resign(bob)

        // Released from escrow and taken, exactly as a staked game's boost is:
        // the reserve, its release and the fee, all under the game.
        assertThat(pending(alice)).isEqualByComparingTo("0")
        assertThat(available(alice)).isEqualByComparingTo("95")
        assertThat(rowsOf(alice).map { it.type }).containsExactly(
            BalanceTxType.GAME_RESERVE,
            BalanceTxType.GAME_RESERVE_RELEASE,
            BalanceTxType.COMMISSION,
        )
        assertThat(rowsOf(alice).single { it.type == BalanceTxType.COMMISSION }.amount).isEqualByComparingTo("-5")
        assertThat(rowsOf(alice)).allSatisfy {
            assertThat(it.referenceType).isEqualTo(MoneyService.REF_LOBBY_GAME)
            assertThat(it.referenceId).isEqualTo(GAME)
        }

        // A free board stakes nothing: the winner is paid nothing for it.
        assertThat(available(bob)).isEqualByComparingTo("100")
        assertThat(rowsOf(bob)).isEmpty()
    }

    @Test
    fun `the boost is the house's whoever wins`() {
        boost(BigDecimal("5"))

        resign(alice)

        assertThat(pending(alice)).isEqualByComparingTo("0")
        assertThat(available(alice)).isEqualByComparingTo("95")
        assertThat(rowsOf(alice).map { it.type }).contains(BalanceTxType.COMMISSION)
        assertThat(rowsOf(alice).map { it.type }).doesNotContain(BalanceTxType.GAME_LOSS)
        assertThat(rowsOf(bob)).isEmpty()
    }

    @Test
    fun `a boosted free board is still casual, rated by nobody`() {
        boost(BigDecimal("5"))

        resign(bob)

        verify(ratingService, never()).settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString())

        val saved = savedGame()

        assertThat(saved.whiteRatingDelta).isNull()
        assertThat(saved.blackRatingDelta).isNull()
        // Nor is it filed as a staked result: a row with a zero stake would
        // sit in every settled_at-bounded window with no money in it.
        assertThat(saved.stakeAmount).isNull()
        assertThat(saved.settledAt).isNull()
    }

    @Test
    fun `a free board nobody boosted writes nothing to the ledger when it ends`() {
        resign(bob)

        assertThat(ledger).isEmpty()
        assertThat(available(alice)).isEqualByComparingTo("100")
        assertThat(available(bob)).isEqualByComparingTo("100")
    }

    /** What `LobbyService.setGameCommission` escrows for the creator's boost. */
    private fun boost(amount: BigDecimal) {
        money.reserve(alice, GAME, amount)

        assertThat(pending(alice)).isEqualByComparingTo(amount)
    }

    private fun resign(user: User) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(user)

        service.persistInteraction(
            authentication,
            GAME,
            StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.RESIGN),
        )
    }

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    private fun available(user: User): BigDecimal = balances.getValue(user.id!!).availableAmount

    private fun pending(user: User): BigDecimal = balances.getValue(user.id!!).pendingAmount

    private fun rowsOf(user: User): List<BalanceTransaction> = ledger.filter { it.user.id == user.id }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** A free board off the lobby under way, alice its creator and white, bob black. */
    private fun freeBoard() =
        Game(
            id = GAME,
            lobby =
                LobbyGame(
                    id = GAME,
                    bet = BigDecimal.ZERO,
                    timeLimit = GameTimeLimit.UNLIMITED,
                    time = 300_000,
                    variant = GameVariant.CLASSIC,
                    recordable = false,
                    side = GameSideSelection.WHITE,
                    creatorNickname = "alice",
                    type = GameType.PUBLIC,
                    creator = alice,
                    whitePlayer = alice,
                    blackPlayer = bob,
                ),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.UNLIMITED,
            status = GameStatus.PROGRESS,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
        )

    private companion object {
        const val GAME = "g1"

        val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))
    }
}
