package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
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
import java.util.Date
import java.util.Optional

/**
 * Colours alternate between the rounds of a series (EG-501): round 1 is played
 * as the lobby seated it, and every rematch swaps the seats — free and staked
 * alike. The new white moves first, on the first-move deadline and the clock;
 * each player's wins and rating change so far go with them into the other
 * seat; and whatever round 2 settles, it settles for the players who sat in it.
 */
class GameServiceSeatSwapTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val userService = mock(UserService::class.java)

    @Suppress("UNCHECKED_CAST")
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
            gameRoundRepository = gameRoundRepository,
            lichessMapper = object : LichessMapper() {},
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            fairPlayRefundRepository = mock(FairPlayRefundRepository::class.java),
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

    private fun <T> nn(value: T?): T = value as T

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    /**
     * Round [round] just ended — [winner] won it by resignation — and [offerer]
     * offers the next one. [white] and [black] sit as the lobby has them now.
     */
    private fun finished(
        round: Int = 1,
        white: User = alice,
        black: User = bob,
        winner: GameSide = GameSide.WHITE,
        offerer: User = white,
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
                recordable = false,
                side = GameSideSelection.WHITE,
                creatorNickname = "alice",
                type = GameType.PUBLIC,
                creator = alice,
                whitePlayer = white,
                blackPlayer = black,
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = GameStatus.RESIGN,
        currentRoundNumber = round,
        currentSide = null,
        winnerSide = winner,
        whitePlayerNickname = white.nickname,
        blackPlayerNickname = black.nickname,
        whitePlayerTime = 61_000,
        blackPlayerTime = 12_000,
        conclusionReason = GameConclusionReason.RESIGNATION,
        offerNickname = offerer.nickname,
        rematchOffered = true,
        settled = true,
        settledAt = Date(),
    )

    /** A round of the series as its row keeps it. */
    private fun played(
        game: Game,
        number: Int,
        winner: GameSide?,
        white: User?,
        black: User?,
    ) = GameRound(game = game, number = number, status = GameStatus.RESIGN).also {
        it.winnerSide = winner
        it.whitePlayerId = white?.id
        it.blackPlayerId = black?.id
        it.whitePlayerNickname = white?.nickname
        it.blackPlayerNickname = black?.nickname
    }

    private fun rounds(vararg rounds: GameRound) {
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc("g1")).willReturn(rounds.toList())
    }

    private fun confirm() = StompGameInteractionDto(interaction = GameInteraction.REMATCH, action = GameAction.CONFIRM)

    @BeforeEach
    fun setUp() {
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
    }

    @Test
    @GameRule("GR-ROUND-11")
    fun `a rematch swaps the seats, and the player who sat black moves first`() {
        val before = System.currentTimeMillis()
        val board = finished().copy(whitePlayerScore = 1, blackPlayerScore = 0)

        // Alice won round 1 as white.
        rounds(played(board, 1, GameSide.WHITE, white = alice, black = bob))

        val round2 = service.rematch(confirm(), bob, board)

        assertThat(round2.lobby.whitePlayer).isEqualTo(bob)
        assertThat(round2.lobby.blackPlayer).isEqualTo(alice)
        assertThat(round2.whitePlayerNickname).isEqualTo("bob")
        assertThat(round2.blackPlayerNickname).isEqualTo("alice")
        // The new white is the side to move, on the first-move deadline and a
        // full clock — both clocks full, whoever had less left in round 1.
        assertThat(round2.currentSide).isEqualTo(GameSide.WHITE)
        assertThat(round2.firstMoveDeadline?.time).isBetween(before + 30_000, System.currentTimeMillis() + 30_000)
        assertThat(round2.whitePlayerTime).isEqualTo(180_000)
        assertThat(round2.blackPlayerTime).isEqualTo(180_000)
        // Her win goes with her: it is black's number now.
        assertThat(round2.whitePlayerScore).isEqualTo(0)
        assertThat(round2.blackPlayerScore).isEqualTo(1)
    }

    @Test
    fun `a free series alternates the colours too`() {
        val round2 = service.rematch(confirm(), bob, finished(bet = "0"))

        assertThat(round2.lobby.whitePlayer).isEqualTo(bob)
        assertThat(round2.whitePlayerNickname).isEqualTo("bob")
    }

    @Test
    fun `every rematch swaps them again`() {
        // Round 2 had bob white; round 3 is alice's white again.
        val round3 = service.rematch(confirm(), alice, finished(round = 2, white = bob, black = alice, offerer = bob))

        assertThat(round3.currentRoundNumber).isEqualTo(3)
        assertThat(round3.lobby.whitePlayer).isEqualTo(alice)
        assertThat(round3.lobby.blackPlayer).isEqualTo(bob)
        assertThat(round3.whitePlayerNickname).isEqualTo("alice")
        assertThat(round3.blackPlayerNickname).isEqualTo("bob")
    }

    @Test
    fun `each player's wins go with them into the other seat`() {
        // Alice won round 1 as white: 1 – 0 on the board. In round 2 she sits
        // black, and the board reads 0 – 1.
        val board = finished().copy(whitePlayerScore = 1, blackPlayerScore = 0)

        rounds(played(board, 1, GameSide.WHITE, white = alice, black = bob))

        val round2 = service.rematch(confirm(), bob, board)

        assertThat(round2.whitePlayerScore).isEqualTo(0)
        assertThat(round2.blackPlayerScore).isEqualTo(1)
    }

    @Test
    fun `a swapped game keeps every player's own numbers with them`() {
        val swapped =
            finished()
                .copy(whitePlayerScore = 1, blackPlayerScore = 0, whiteRatingDelta = 8, blackRatingDelta = -8)
                .withSeatsSwapped()

        assertThat(swapped.lobby.whitePlayer).isEqualTo(bob)
        assertThat(swapped.lobby.blackPlayer).isEqualTo(alice)
        assertThat(swapped.whitePlayerNickname).isEqualTo("bob")
        assertThat(swapped.blackPlayerNickname).isEqualTo("alice")
        assertThat(swapped.whitePlayerScore).isEqualTo(0)
        assertThat(swapped.blackPlayerScore).isEqualTo(1)
        assertThat(swapped.whiteRatingDelta).isEqualTo(-8)
        assertThat(swapped.blackRatingDelta).isEqualTo(8)
    }

    @Test
    fun `the score the next round opens with is recounted from the rounds`() {
        // Counters a release before EG-445 left off: the rounds are the record.
        val board = finished().copy(whitePlayerScore = 5, blackPlayerScore = 3)

        rounds(played(board, 1, GameSide.WHITE, white = alice, black = bob))

        val round2 = service.rematch(confirm(), bob, board)

        assertThat(round2.whitePlayerScore).isEqualTo(0)
        assertThat(round2.blackPlayerScore).isEqualTo(1)
    }

    @Test
    fun `each player's rating change so far goes with them into the other seat`() {
        // The row adds every round's change to the seat's running total; after
        // the swap the seat's total must still be its player's.
        val board = finished().copy(whiteRatingDelta = 8, blackRatingDelta = -8)

        val round2 = service.rematch(confirm(), bob, board)

        assertThat(round2.whiteRatingDelta).isEqualTo(-8)
        assertThat(round2.blackRatingDelta).isEqualTo(8)
    }

    @Test
    fun `a round kept without its seats is given the seats it was played in before they swap`() {
        // A row written before rounds kept their seats (a replica of the
        // release before, mid-deploy): read after the swap, it would fall back
        // to the new seats and credit the other player.
        val board = finished()
        val bare = played(board, 1, GameSide.WHITE, white = null, black = null)

        rounds(bare)

        service.rematch(confirm(), bob, board)

        verify(gameRoundRepository).save(bare)
        assertThat(bare.whitePlayerId).isEqualTo(alice.id)
        assertThat(bare.blackPlayerId).isEqualTo(bob.id)
        assertThat(bare.whitePlayerNickname).isEqualTo("alice")
        assertThat(bare.blackPlayerNickname).isEqualTo("bob")
    }

    @Test
    fun `a round missing some of its seats keeps the ones it has`() {
        val board = finished()
        val partial = played(board, 1, GameSide.WHITE, white = bob, black = alice)

        partial.whitePlayerNickname = null
        partial.blackPlayerNickname = null
        rounds(partial)

        service.rematch(confirm(), bob, board)

        assertThat(partial.whitePlayerId).isEqualTo(bob.id)
        assertThat(partial.blackPlayerId).isEqualTo(alice.id)
        assertThat(partial.whitePlayerNickname).isEqualTo("alice")
        assertThat(partial.blackPlayerNickname).isEqualTo("bob")
    }

    @Test
    fun `a round that kept its seats is left as it is`() {
        val board = finished()

        rounds(played(board, 1, GameSide.WHITE, white = alice, black = bob))

        service.rematch(confirm(), bob, board)

        verify(gameRoundRepository, never()).save(nn(any(GameRound::class.java)))
    }

    @Test
    fun `round 2's stake and rating are settled for the players who sat in it`() {
        val round2 = service.rematch(confirm(), bob, finished())
        val authentication = mock(Authentication::class.java)

        // Alice, black in round 2, resigns it: bob, white, wins.
        given(userService.getAuthenticatedUser(authentication)).willReturn(alice)
        // Both have moved: a board under way can be resigned.
        given(gameRepository.findById("g1")).willReturn(Optional.of(round2.copy(status = GameStatus.PROGRESS)))
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(ratingService.settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString()))
            .willReturn(RatingService.Settlement(whiteDelta = 8, blackDelta = -8, whiteAfter = 1508, blackAfter = 1492))
        given(moneyService.settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), nn(any())))
            .willReturn(SettlementSummary(stake = BigDecimal("10"), rake = BigDecimal("0.50"), settled = true))

        service.persistInteraction(
            authentication,
            "g1",
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.RESIGN),
        )

        verify(moneyService).settle(
            lobbyGameId = "g1",
            stake = BigDecimal("10"),
            whiteUserId = bob.id!!,
            blackUserId = alice.id!!,
            winnerUserId = bob.id!!,
        )
        verify(ratingService).settle(nn(eq(bob)), nn(eq(alice)), nn(any()), eq(1.0), nn(eq("g1")))

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.winnerSide).isEqualTo(GameSide.WHITE)
        assertThat(saved.value.whitePlayerNickname).isEqualTo("bob")
    }
}
