package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.math.BigDecimal
import java.util.Date

/**
 * What a rematch may do to a board, and what the next round starts with.
 *
 * Prod game 9je9uqI5 (2026-09-16): round 2 carried round 1's "draw by
 * agreement" under its moves and reported itself settled for round 1's stake,
 * and a double-tap on Accept would have opened round 3 over an empty round 2.
 */
class GameServiceRematchTest {
    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate =
        (mock(RedisTemplate::class.java) as RedisTemplate<String, Any>).also {
            given(it.opsForZSet()).willReturn(zSet)
        }

    private val timersCache = mock(Cache::class.java)

    private val cacheManager =
        mock(CacheManager::class.java).also {
            given(it.getCache(anyString())).willReturn(mock(Cache::class.java))
            given(it.getCache("timers_cache")).willReturn(timersCache)
        }

    private val gamePresenceService = mock(GamePresenceService::class.java)

    private val captureLapses = mock(GameCaptureLapses::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = mock(GameRepository::class.java),
            gamePresenceService = gamePresenceService,
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(com.playchess2earn.chess.money.MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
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
            captureLapses = captureLapses,
        )

    private val white = User(id = 1L, email = "u1@example.com", nickname = "u1", roles = listOf(UserRole.USER))
    private val black = User(id = 2L, email = "u2@example.com", nickname = "u2", roles = listOf(UserRole.USER))

    /** A board that just ended in an agreed draw, settled, with round 1's money on it. */
    private fun drawnBoard(
        status: GameStatus = GameStatus.DRAW,
        type: GameType = GameType.PUBLIC,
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
                    recordable = true,
                    side = GameSideSelection.RANDOM,
                    creatorNickname = "u1",
                    type = type,
                    creator = white,
                    whitePlayer = white,
                    blackPlayer = black,
                ),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = status,
            currentRoundNumber = 1,
            whitePlayerNickname = "u1",
            blackPlayerNickname = "u2",
            conclusionReason = GameConclusionReason.AGREEMENT,
            concludedBy = "u2",
            stakeAmount = BigDecimal("10"),
            rakeAmount = BigDecimal("0.50"),
            settled = true,
            settledAt = Date(),
        )

    private fun offer() = StompGameInteractionDto(interaction = GameInteraction.REMATCH, action = GameAction.OFFER)

    private fun confirm() = StompGameInteractionDto(interaction = GameInteraction.REMATCH, action = GameAction.CONFIRM)

    private fun cancel() = StompGameInteractionDto(interaction = GameInteraction.REMATCH, action = GameAction.CANCEL)

    private fun offered(status: GameStatus = GameStatus.DRAW) = service.rematch(offer(), white, drawnBoard(status))

    private fun refusedWith(
        code: StompErrorCode,
        call: () -> Unit,
    ) = assertThatThrownBy(call)
        .isInstanceOfSatisfying(GameException::class.java) { assertThat(it.code).isEqualTo(code) }

    @Test
    @GameRule("GR-ROUND-05")
    fun `a new round starts with nothing left over from the last one`() {
        val round2 = service.rematch(confirm(), black, offered())

        assertThat(round2.status).isEqualTo(GameStatus.START)
        assertThat(round2.currentRoundNumber).isEqualTo(2)
        // The ending line under the move list reads the reason whenever there is
        // one; round 1's must not sit under round 2's moves.
        assertThat(round2.conclusionReason).isNull()
        assertThat(round2.concludedBy).isNull()
        // Nothing has been settled for a round nobody has played yet.
        assertThat(round2.stakeAmount).isNull()
        assertThat(round2.rakeAmount).isNull()
        assertThat(round2.settled).isNull()
        assertThat(round2.settledAt).isNull()
    }

    @Test
    fun `a new round starts with no clock deadline and no grace window from the last one`() {
        // A timer written by a move that raced the end of round 1, or a grace
        // window armed by a disconnect that raced it, outlives the round; the
        // rematch puts the board back in progress, and either would then time
        // out or forfeit round 2 — on a staked board, paying out its escrow.
        service.rematch(confirm(), black, offered())

        verify(timersCache).evict("g1")
        verify(zSet).remove(GameService.TIMER_DEADLINES, "g1")
        verify(gamePresenceService).clear("g1")
    }

    @Test
    fun `a new round starts with no capture lapse from the last one`() {
        // A lapse is keyed by side, and the rematch swaps the seats (EG-501):
        // one the monitor armed as round 1 ended would run on in round 2
        // against the other player, and its wcd or bcd would show on a board
        // nobody has lapsed on.
        service.rematch(confirm(), black, offered())

        verify(captureLapses).clear("g1")
    }

    @Test
    fun `a new round's first moves are on the deadline too`() {
        // Not only round 1's: a rematch nobody plays held both stakes for a day
        // just the same (EG-492).
        val before = System.currentTimeMillis()

        val round2 = service.rematch(confirm(), black, offered())

        assertThat(round2.firstMoveDeadline?.time)
            .isBetween(before + 30_000, System.currentTimeMillis() + 30_000)
    }

    @Test
    fun `an offer alone leaves the last round's clock and presence as they are`() {
        offered()

        verify(timersCache, never()).evict("g1")
        verify(gamePresenceService, never()).clear("g1")
    }

    @ParameterizedTest
    @EnumSource(GameStatus::class, names = ["FINISH", "TIMEOUT", "DRAW", "RESIGN", "FORFEIT"])
    @GameRule("GR-ROUND-03")
    fun `every real conclusion can be replayed`(status: GameStatus) {
        assertThatCode { service.rematch(confirm(), black, offered(status)) }
            .doesNotThrowAnyException()
    }

    @Test
    @GameRule("GR-ROUND-04")
    fun `a rematch cannot be confirmed twice`() {
        // The client's Accept has no debounce and the frame that would disable
        // it is still in flight; the second CONFIRM must be a refusal, not round 3.
        val round2 = service.rematch(confirm(), black, offered())

        refusedWith(StompErrorCode.UNABLE_TO_CONFIRM_OFFER) { service.rematch(confirm(), black, round2) }
    }

    @Test
    fun `a rematch cannot be confirmed without a standing offer`() {
        refusedWith(StompErrorCode.UNABLE_TO_CONFIRM_OFFER) { service.rematch(confirm(), black, drawnBoard()) }
    }

    @Test
    @GameRule("GR-INTER-03")
    fun `the offerer cannot accept their own rematch`() {
        refusedWith(StompErrorCode.OFFER_SENT_TO_SELF) { service.rematch(confirm(), white, offered()) }
    }

    @Test
    @GameRule("GR-ROUND-01")
    fun `a rematch cannot be offered while the board is still being played`() {
        refusedWith(StompErrorCode.UNABLE_TO_CONFIRM_OFFER) {
            service.rematch(offer(), white, drawnBoard(status = GameStatus.PROGRESS))
        }
    }

    @Test
    fun `a rematch cannot be confirmed while the board is still being played`() {
        // An offer that survived into a live round (or a stale frame) must not
        // abandon the running board.
        val live = offered().copy(status = GameStatus.PROGRESS)

        refusedWith(StompErrorCode.UNABLE_TO_CONFIRM_OFFER) { service.rematch(confirm(), black, live) }
    }

    /** An arena pairing that has just ended: the tournament holds the money, the board carries none. */
    private fun arenaBoard() = drawnBoard(type = GameType.TOURNAMENT, bet = "0")

    @Test
    @GameRule("GR-ROUND-09")
    fun `an arena board is not replayed`() {
        // The arena pairs both players again within a second, and the
        // tournament counts a pairing once: a rematch on its board would be a
        // rated game outside the tournament, played while each of them sits at
        // their next arena board.
        refusedWith(StompErrorCode.UNABLE_TO_CONFIRM_OFFER) { service.rematch(offer(), white, arenaBoard()) }
    }

    @Test
    fun `an offer that stood on an arena board is not accepted`() {
        val standing = arenaBoard().copy(offerNickname = "u1", rematchOffered = true)

        refusedWith(StompErrorCode.UNABLE_TO_CONFIRM_OFFER) { service.rematch(confirm(), black, standing) }
    }

    @Test
    fun `an offer that stood on an arena board can still be declined`() {
        // Offers made before arena rematches were refused must not be stuck.
        val standing = arenaBoard().copy(offerNickname = "u1", rematchOffered = true)

        assertThatCode { service.rematch(cancel(), black, standing) }.doesNotThrowAnyException()
    }

    @Test
    @GameRule("GR-ROUND-02")
    fun `an aborted board is not replayed`() {
        // Aborting already refunded both stakes and took the commission; the
        // client offers 'find a new game' there, not a rematch.
        refusedWith(StompErrorCode.UNABLE_TO_CONFIRM_OFFER) {
            service.rematch(offer(), white, drawnBoard(status = GameStatus.CANCEL))
        }
    }

    @Test
    fun `declining a rematch needs a standing rematch offer`() {
        // A draw offer on a live board sets offerNickname too; a stray rematch
        // CANCEL must not eat it.
        val drawOffered = drawnBoard(status = GameStatus.OFFER_DRAW).copy(rematchOffered = null)

        refusedWith(StompErrorCode.UNABLE_TO_CANCEL_GAME) { service.rematch(cancel(), black, drawOffered) }
    }

    @Test
    @GameRule("GR-INTER-13")
    fun `a board that ended with a draw offer standing can still be rematched`() {
        // The flag fell while a draw offer was on the table: the offer's name is
        // still on the row. A finished board carries only a rematch offer, so
        // that leftover must not read as one already standing.
        val leftover = drawnBoard(status = GameStatus.TIMEOUT).copy(offerNickname = "u2", rematchOffered = null)

        val offered = service.rematch(offer(), white, leftover)

        assertThat(offered.rematchOffered).isTrue()
        assertThat(offered.offerNickname).isEqualTo("u1")
    }

    @Test
    fun `declining a standing rematch offer clears it`() {
        val declined = service.rematch(cancel(), black, offered())

        assertThat(declined.rematchOffered).isFalse()
        assertThat(declined.offerNickname).isNull()
        assertThat(declined.currentRoundNumber).isEqualTo(1)
    }
}
