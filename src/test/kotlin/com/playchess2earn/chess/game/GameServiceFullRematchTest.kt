package com.playchess2earn.chess.game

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
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import jakarta.persistence.OptimisticLockException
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
 * A Full rematch opens no second Full seat (GR-PRES-18, EG-639).
 *
 * A finished board holds no seat, so without this a player could sit down at
 * a new Full table and then confirm an old opponent's rematch — and one "Stop
 * sharing" would lapse two games. The rematch asks the lobby's own rule: the
 * offerer at the offer, both seats at the confirmation, before any stake
 * moves. The refusal goes to the player who acted, on the code the client
 * already reads, and says nothing about where the other player sits.
 */
class GameServiceFullRematchTest {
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

    /**
     * Round 1 of a staked board, Full unless [recordable] says otherwise,
     * resigned by white and settled; a rematch offer by [offeredBy] standing.
     */
    private fun finished(
        recordable: Boolean = true,
        offeredBy: String? = null,
    ) = Game(
        id = "g1",
        lobby =
            LobbyGame(
                id = "g1",
                bet = stake,
                timeLimit = GameTimeLimit.LIMITED,
                time = 180_000,
                variant = GameVariant.CLASSIC,
                recordable = recordable,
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
        stakeAmount = stake,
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

    /** [user] sends [interaction] on the board as it stands, through the command's own transaction. */
    private fun send(
        user: User,
        board: Game,
        interaction: StompGameInteractionDto,
    ): GameException {
        given(userService.getAuthenticatedUser(authentication)).willReturn(user)
        given(gameRepository.findById("g1")).willReturn(Optional.of(board))
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        return refusal { service.persistInteraction(authentication, "g1", interaction) }
    }

    private fun refusal(call: () -> Unit): GameException = catchThrowableOfType(GameException::class.java) { call() }

    /** [user] already sits at another Full table: the lobby's rule refuses them. */
    private fun holdsFullSeat(user: User) {
        willThrow(
            CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.FULL_TABLE_HELD,
                "You already have a Full table — finish or cancel it first",
            ),
        ).given(lobbyService)
            .requireFullSeatFree(user)
    }

    private fun verifyNoStakeTaken() {
        verify(moneyService, never()).reserve(nn(any(User::class.java)), anyString(), nn(any(BigDecimal::class.java)))
    }

    // ------------------------------------------------------- the confirmation

    @Test
    fun `a Full rematch is refused to a player who sits at another Full table, before any stake moves`() {
        holdsFullSeat(black)

        val refused = send(black, finished(offeredBy = "u1"), confirmDto)

        assertThat(refused.code).isEqualTo(StompErrorCode.UNABLE_TO_CONFIRM_OFFER)
        assertThat(refused.message).isEqualTo("You already have a Full table — finish or cancel it first")
        assertThat(refused.userId).isEqualTo(2L)
        verifyNoStakeTaken()
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `a Full rematch is refused when the opponent sits at another Full table, without saying where`() {
        // White offered, then sat down at a new Full table before black
        // accepted. Black is told only that the opponent is busy elsewhere.
        holdsFullSeat(white)

        val refused = send(black, finished(offeredBy = "u1"), confirmDto)

        assertThat(refused.code).isEqualTo(StompErrorCode.UNABLE_TO_CONFIRM_OFFER)
        assertThat(refused.message).isEqualTo("Your opponent is at another Full table right now")
        assertThat(refused.userId).isEqualTo(2L)
        verifyNoStakeTaken()
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `a Full rematch asks for both seats, lowest id first, before the stakes are taken`() {
        // Every rematch swaps the seats (EG-501), so on round 2 u2, the higher
        // id, plays white and the lobby lists them first; u2 accepts, too. The
        // claims are still taken lowest id first, so two transactions over one
        // pair of players queue in one order whichever round they are on.
        val round2 = finished(offeredBy = "u1").withSeatsSwapped().copy(currentRoundNumber = 2)

        assertThat(round2.lobby.whitePlayer?.id).isEqualTo(2L)

        confirm(black, round2)

        val order = inOrder(lobbyService, moneyService)

        // `white` is u1, id 1, seated black this round; `black` is u2, id 2.
        order.verify(lobbyService).requireFullSeatFree(white)
        order.verify(lobbyService).requireFullSeatFree(black)
        order.verify(moneyService).reserve(white, "g1", stake)
    }

    @Test
    fun `a second copy of a Full rematch confirmation that waited on the first is answered as a stale board, not as another table`() {
        // The Accept has no debounce. The second copy read the board before the
        // first committed, waited on its claims, and then finds both players
        // seated at the round the first one opened: this very board, replaced.
        holdsFullSeat(white)
        given(gameRepository.findVersionById("g1")).willReturn(1L)

        assertThatThrownBy { confirm(black, finished(offeredBy = "u1")) }
            .isInstanceOf(OptimisticLockException::class.java)

        verifyNoStakeTaken()
    }

    // ---------------------------------------------------------------- the offer

    @Test
    fun `a Full rematch offer by a player who sits at another Full table is refused`() {
        holdsFullSeat(white)

        val refused = send(white, finished(), offerDto)

        assertThat(refused.code).isEqualTo(StompErrorCode.UNABLE_TO_CONFIRM_OFFER)
        assertThat(refused.message).isEqualTo("You already have a Full table — finish or cancel it first")
        assertThat(refused.userId).isEqualTo(1L)
        // The board is never written, so no rematch offer stands on it.
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `a Full rematch offer asks only the offerer`() {
        val offered = offer(white, finished())

        verify(lobbyService).requireFullSeatFree(white)
        verify(lobbyService, never()).requireFullSeatFree(black)
        assertThat(offered.rematchOffered).isTrue()
    }

    // ------------------------------------------------------------------ Off

    @Test
    fun `an Off rematch never asks`() {
        offer(white, finished(recordable = false))
        confirm(black, finished(recordable = false, offeredBy = "u1"))

        verify(lobbyService, never()).requireFullSeatFree(nn(any(User::class.java)))
    }
}
