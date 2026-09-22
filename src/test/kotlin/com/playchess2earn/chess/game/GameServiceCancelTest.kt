package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Optional

/**
 * A player aborting a game they started.
 *
 * Two things have to be true at once here, and neither was: the escrow has to
 * come back, and the result screen has to be able to say so. The path charged
 * the cancel penalty and left both stakes locked, then saved a row with no
 * settlement columns — so the payout breakdown rendered nothing at all.
 */
class GameServiceCancelTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val userService = mock(UserService::class.java)
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            fairPlayRefundRepository = mock(FairPlayRefundRepository::class.java),
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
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

    private fun <T> nn(value: T?): T = value as T

    private val authentication = mock(Authentication::class.java)

    private val alice =
        mock(User::class.java).also {
            given(it.nickname).willReturn("alice")
        }

    private fun lobby(bet: String) =
        LobbyGame(
            id = "g1",
            bet = BigDecimal(bet),
            timeLimit = GameTimeLimit.UNLIMITED,
            variant = GameVariant.CLASSIC,
            recordable = true,
            side = GameSideSelection.RANDOM,
            creatorNickname = "alice",
            type = GameType.PUBLIC,
            creator = mock(User::class.java),
        )

    private fun game(bet: String = "10") =
        Game(
            id = "g1",
            lobby = lobby(bet),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.UNLIMITED,
            status = GameStatus.START,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
        )

    private fun stubInfrastructure(bet: String = "10") {
        given(userService.getAuthenticatedUser(authentication)).willReturn(alice)
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(bet)))
        // cleanUp() touches these caches / redis — stub so the !! and calls don't NPE.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(moneyService.cancelReserve(anyString())).willReturn(true)
    }

    /** [game] with [plies] of 1.e4 e5 played this round, as the row keeps them. */
    private fun played(
        game: Game,
        plies: Int,
    ): Game {
        val moves = listOf(Triple("e2", "e4", "e4"), Triple("e7", "e5", "e5")).take(plies)

        return game.copy(
            allMoves =
                moves.mapIndexed { index, (from, to, san) ->
                    GameMove(
                        gameId = "g1",
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = from,
                        toSquare = to,
                        piece = 'P',
                        san = san,
                        uci = from + to,
                        side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                        time = 0L,
                        whitePlayerTime = 0,
                        blackPlayerTime = 0,
                    )
                },
            sans = moves.joinToString(" ") { it.third }.ifEmpty { null },
            halfMoves = plies,
        )
    }

    private fun cancel() =
        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.CANCEL, interaction = GameInteraction.CANCEL_GAME),
        )

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    @Test
    fun `refunds both stakes when a player aborts a started game`() {
        stubInfrastructure()

        cancel()

        // Keyed on the LOBBY id, which is what the reserve was taken against.
        verify(moneyService).cancelReserve("g1")
    }

    @Test
    fun `refunds before charging the cancel penalty`() {
        stubInfrastructure()

        cancel()

        // takeCommission charges min(available, penalty); until the escrow is
        // released the stake is still in pendingAmount, so the order decides
        // whether the player is charged against money they can actually reach.
        val order = inOrder(moneyService)
        order.verify(moneyService).cancelReserve("g1")
        order.verify(moneyService).takeCommission(alice)
    }

    @Test
    @GameRule("GR-SCORE-06")
    fun `stamps the refund so the result card can state it`() {
        stubInfrastructure()

        cancel()

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.CANCEL)
        assertThat(saved.stakeAmount).isEqualByComparingTo("10")
        assertThat(saved.rakeAmount).isEqualByComparingTo("0")
        assertThat(saved.settled).isTrue()
        assertThat(saved.settledAt).isNotNull()
    }

    @Test
    fun `leaves a casual game unstamped`() {
        stubInfrastructure(bet = "0")

        cancel()

        // Nothing was staked, so there is no statement to make — and a zero-money
        // row would still land in every settled_at-bounded window.
        val saved = savedGame()
        assertThat(saved.stakeAmount).isNull()
        assertThat(saved.settledAt).isNull()
    }

    @Test
    fun `reports nothing settled when enforcement is off`() {
        stubInfrastructure()
        given(moneyService.cancelReserve(anyString())).willReturn(false)

        cancel()

        // The arithmetic is true either way; only the claim that it happened is not.
        val saved = savedGame()
        assertThat(saved.stakeAmount).isEqualByComparingTo("10")
        assertThat(saved.settled).isFalse()
    }

    @Test
    @GameRule("GR-INTER-15")
    fun `a takeback does not reopen the abort on a board both have moved on`() {
        // 1.e4 e5 2.Nf3, bob's knight taken back: the board says REVERT_MOVE
        // with both first moves still on it. The status alone used to let
        // either player abort here — stakes back, no result — so a losing
        // player on a staked board could ask for a takeback and, once it
        // was granted, void the game instead of losing it.
        stubInfrastructure()
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(played(game().copy(status = GameStatus.REVERT_MOVE), plies = 2)))

        assertThatThrownBy { cancel() }
            .isInstanceOfSatisfying(GameException::class.java) {
                assertThat(it.code).isEqualTo(StompErrorCode.UNABLE_TO_CANCEL_GAME)
            }
        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(moneyService, never()).cancelReserve(anyString())
    }

    @Test
    fun `a takeback to before the first moves does reopen the abort`() {
        // 1.e4 e5, then e5 taken back: black has not moved, the board is
        // where an abort belongs.
        stubInfrastructure()
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(played(game().copy(status = GameStatus.REVERT_MOVE), plies = 1)))

        cancel()

        assertThat(savedGame().status).isEqualTo(GameStatus.CANCEL)
    }

    @Test
    fun `names the abort as what ended the game`() {
        stubInfrastructure()

        cancel()

        assertThat(savedGame().conclusionReason).isEqualTo(GameConclusionReason.ABORTED)
    }

    @Test
    fun `a resignation names both the rule and the player who chose it`() {
        stubInfrastructure()
        // Resigning needs a game that is actually under way, not merely started.
        given(gameRepository.findById("g1")).willReturn(Optional.of(game().copy(status = GameStatus.PROGRESS)))

        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.RESIGN),
        )

        val saved = savedGame()
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.RESIGNATION)
        assertThat(saved.concludedBy).isEqualTo("alice")
    }

    @Test
    @GameRule("GR-INTER-05")
    fun `an accepted draw offer is named an agreement, and names who offered it`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(alice)
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game().copy(status = GameStatus.OFFER_DRAW, offerNickname = "bob")))
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.DRAW),
        )

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.DRAW)
        // The accept nulls offerNickname in place, so this is the only record of
        // which side proposed it — and the only thing separating an agreed draw
        // from a stalemate on the result screen.
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.AGREEMENT)
        assertThat(saved.concludedBy).isEqualTo("bob")
    }
}
