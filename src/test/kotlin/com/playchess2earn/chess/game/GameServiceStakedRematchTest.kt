package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Date
import java.util.Optional

/**
 * A staked rematch is played for its stake (EG-434, GR-SCORE-08).
 *
 * A rematch used to open round 2 on the same board without escrowing anything:
 * the round was rated, its result card showed a payout, and with enforcement on
 * no money moved — an abort of it even charged the cancel penalty against an
 * empty escrow. Now the rematch escrows both stakes again when it is accepted,
 * after the same checks a join runs for both players, and is refused — to the
 * player it is about, and nobody else — when either may not stake.
 */
class GameServiceStakedRematchTest {
    private val moneyService = mock(MoneyService::class.java)
    private val lobbyService = mock(LobbyService::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate =
        (mock(RedisTemplate::class.java) as RedisTemplate<String, Any>).also {
            given(it.opsForZSet()).willReturn(zSet)
        }

    private val cacheManager =
        mock(CacheManager::class.java).also {
            given(it.getCache(anyString())).willReturn(mock(Cache::class.java))
        }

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
            moneyService = moneyService,
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            fairPlayRefundRepository = mock(com.playchess2earn.chess.money.FairPlayRefundRepository::class.java),
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = userService,
            lobbyService = lobbyService,
            self = self,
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
    private val stake = BigDecimal("10")

    /** Round 1 of a board for [bet], resigned by white and settled; a rematch offer by [offeredBy] standing. */
    private fun finished(
        bet: String = "10",
        offeredBy: String? = null,
    ) = Game(
        id = "g1",
        lobby =
            LobbyGame(
                id = "g1",
                bet = BigDecimal(bet),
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
        status = GameStatus.RESIGN,
        currentRoundNumber = 1,
        winnerSide = GameSide.BLACK,
        whitePlayerNickname = "u1",
        blackPlayerNickname = "u2",
        offerNickname = offeredBy,
        rematchOffered = offeredBy?.let { true },
        stakeAmount = BigDecimal("10"),
        rakeAmount = BigDecimal("0.50"),
        settled = true,
        settledAt = Date(),
    )

    private val offerDto = StompGameInteractionDto(interaction = GameInteraction.REMATCH, action = GameAction.OFFER)

    private val confirmDto = StompGameInteractionDto(interaction = GameInteraction.REMATCH, action = GameAction.CONFIRM)

    private fun offer(
        user: User,
        game: Game,
    ) = service.rematch(offerDto, user, game)

    private fun confirm(
        user: User,
        game: Game,
    ) = service.rematch(confirmDto, user, game)

    private fun refusal(call: () -> Unit): GameException = catchThrowableOfType(GameException::class.java) { call() }

    private fun mayNotStake(
        user: User,
        exception: ApiException = ApiException(HttpStatus.BAD_REQUEST, "Not enough money"),
    ) {
        willThrow(exception).given(lobbyService).requireMayStake(user, stake)
    }

    // ------------------------------------------------------------ the escrow

    @Test
    @GameRule("GR-SCORE-08")
    fun `a confirmed staked rematch escrows both stakes before the board opens`() {
        val round2 = confirm(black, finished(offeredBy = "u1"))

        // Lowest id first, whoever accepted: two transactions over the same
        // pair of balances take their locks in one order and never deadlock.
        val escrow = inOrder(moneyService)

        escrow.verify(moneyService).reserve(white, "g1", stake)
        escrow.verify(moneyService).reserve(black, "g1", stake)
        assertThat(round2.currentRoundNumber).isEqualTo(2)
        assertThat(round2.status).isEqualTo(GameStatus.START)
    }

    @Test
    fun `both players are cleared to stake before either stake is taken`() {
        confirm(black, finished(offeredBy = "u1"))

        // The one who accepted first: their own refusal is the one to name.
        val order = inOrder(lobbyService, moneyService)

        order.verify(lobbyService).requireMayStake(black, stake)
        order.verify(lobbyService).requireMayStake(white, stake)
        order.verify(moneyService).reserve(white, "g1", stake)
    }

    @Test
    fun `a free board's rematch touches no money and asks nobody`() {
        confirm(black, finished(bet = "0", offeredBy = "u1"))

        verifyNoInteractions(moneyService)
        verifyNoInteractions(lobbyService)
    }

    // ---------------------------------------------------------------- the offer

    @Test
    fun `an offer on a staked board asks only whether the offerer may stake`() {
        offer(white, finished())

        verify(lobbyService).requireMayStake(white, stake)
        verifyNoMoreInteractions(lobbyService)
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `an offer the offerer may not stake is refused to them alone`() {
        mayNotStake(white)

        val refused = refusal { offer(white, finished()) }

        assertThat(refused.code).isEqualTo(StompErrorCode.STAKE_REFUSED)
        assertThat(refused.userId).isEqualTo(1L)
    }

    // ------------------------------------------------------------- the confirm

    @Test
    fun `a confirm is refused to the player who may not stake`() {
        mayNotStake(black)

        val refused = refusal { confirm(black, finished(offeredBy = "u1")) }

        assertThat(refused.code).isEqualTo(StompErrorCode.STAKE_REFUSED)
        assertThat(refused.userId).isEqualTo(2L)
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `a confirm is refused, without saying why, when the opponent may not stake`() {
        // White offered, then hit a loss limit (or spent the money) before black
        // accepted. Black is told only that it cannot be played; white's limits
        // are nobody else's business.
        mayNotStake(white, CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.RG_LOSS_LIMIT, "Daily loss limit reached"))

        val refused = refusal { confirm(black, finished(offeredBy = "u1")) }

        assertThat(refused.code).isEqualTo(StompErrorCode.OPPONENT_STAKE_REFUSED)
        assertThat(refused.userId).isEqualTo(2L)
        assertThat(refused.message).doesNotContainIgnoringCase("limit")
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `a stake that fails to escrow is refused to the player it failed on`() {
        willThrow(ApiException(HttpStatus.BAD_REQUEST, "Not enough money"))
            .given(moneyService)
            .reserve(black, "g1", stake)

        val refused = refusal { confirm(black, finished(offeredBy = "u1")) }

        assertThat(refused.code).isEqualTo(StompErrorCode.STAKE_REFUSED)
        assertThat(refused.userId).isEqualTo(2L)
    }

    @Test
    fun `a stake that fails to escrow on the opponent is the opponent's refusal`() {
        willThrow(ApiException(HttpStatus.BAD_REQUEST, "Not enough money"))
            .given(moneyService)
            .reserve(white, "g1", stake)

        val refused = refusal { confirm(black, finished(offeredBy = "u1")) }

        assertThat(refused.code).isEqualTo(StompErrorCode.OPPONENT_STAKE_REFUSED)
        assertThat(refused.userId).isEqualTo(2L)
    }

    @Test
    fun `escrow still held from an earlier round refuses the confirm`() {
        // settle() books whatever a player holds beyond the stake as commission,
        // so a leftover under the board's one key would quietly become house
        // revenue in the next round. That is a platform fault, not the player's.
        given(moneyService.holdsEscrow("g1")).willReturn(true)

        val refused = refusal { confirm(black, finished(offeredBy = "u1")) }

        assertThat(refused.code).isEqualTo(StompErrorCode.UNABLE_TO_CONFIRM_OFFER)
        assertThat(refused.userId).isNull()
        verify(moneyService, never()).reserve(nn(any(User::class.java)), anyString(), nn(any(BigDecimal::class.java)))
    }

    @Test
    fun `nothing is saved when a stake is refused`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(black)
        given(gameRepository.findById("g1")).willReturn(Optional.of(finished(offeredBy = "u1")))
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        mayNotStake(black)

        assertThatThrownBy { service.persistInteraction(authentication, "g1", confirmDto) }
            .isInstanceOf(GameException::class.java)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }
}
