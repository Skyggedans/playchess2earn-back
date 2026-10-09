package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import java.math.BigDecimal

/**
 * A round won by a player a fair-play verdict found guilty counts nowhere —
 * neither in the series score nor in head-to-head — and counts again when the
 * verdict is overturned on appeal (EG-445). The mark carries the case's id, so
 * an overturn lifts exactly its own.
 */
class RoundAnnulmentServiceTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val headToHeadRepository = mock(HeadToHeadRepository::class.java)
    private val cacheManager = mock(CacheManager::class.java)
    private val cache = mock(Cache::class.java)

    private val service =
        RoundAnnulmentService(
            gameRepository = gameRepository,
            gameRoundRepository = gameRoundRepository,
            headToHeadRepository = headToHeadRepository,
            cacheManager = cacheManager,
            gameService = mock(GameService::class.java),
        )

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    private fun game(bet: BigDecimal = BigDecimal.TEN) =
        Game(
            id = "g1",
            lobby =
                LobbyGame(
                    id = "g1",
                    bet = bet,
                    timeLimit = GameTimeLimit.LIMITED,
                    variant = GameVariant.CLASSIC,
                    recordable = false,
                    side = GameSideSelection.RANDOM,
                    creatorNickname = "alice",
                    type = GameType.PUBLIC,
                    creator = alice,
                    whitePlayer = alice,
                    blackPlayer = bob,
                ),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = GameStatus.RESIGN,
            currentRoundNumber = 2,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
        )

    private fun round(
        game: Game,
        number: Int,
        status: GameStatus,
        winner: GameSide?,
    ) = GameRound(game = game, number = number, status = status).also {
        it.winnerSide = winner
        it.whitePlayerId = alice.id
        it.blackPlayerId = bob.id
        it.whitePlayerNickname = "alice"
        it.blackPlayerNickname = "bob"
    }

    private lateinit var round1: GameRound
    private lateinit var round2: GameRound

    /** Alice won round 1, bob round 2: one each until a verdict says otherwise. */
    private fun series(bet: BigDecimal = BigDecimal.TEN) {
        val game = game(bet)

        round1 = round(game, 1, GameStatus.RESIGN, GameSide.WHITE)
        round2 = round(game, 2, GameStatus.RESIGN, GameSide.BLACK)

        given(gameRoundRepository.findByGameIdAndNumber("g1", 1)).willReturn(round1)
        given(gameRoundRepository.findByGameIdAndNumber("g1", 2)).willReturn(round2)
        given(gameRoundRepository.findAllByGameIdOrderByNumberAsc("g1")).willReturn(listOf(round1, round2))
        // Unmarked rows, as the conditional update finds them.
        given(gameRoundRepository.markAnnulled(anyLong(), anyString(), anyInt())).willReturn(1)
    }

    @BeforeEach
    fun setUp() {
        given(cacheManager.getCache("games_cache")).willReturn(cache)
        given(headToHeadRepository.findSeats("g1")).willReturn(HeadToHeadSeats(1L, "alice", 2L, "bob"))
    }

    @Test
    @GameRule("GR-SCORE-11")
    fun `a round won by a player found guilty counts nowhere until the verdict is overturned`() {
        series()

        assertThat(service.annulWonBy(caseId = 9L, gameId = "g1", roundNumber = 1, accusedNickname = "alice")).isTrue()

        assertThat(round1.annulledByCaseId).isEqualTo(9L)
        verify(gameRoundRepository).markAnnulled(9L, "g1", 1)
        verify(gameRepository).updateSeriesScore("g1", white = 0, black = 1)

        given(gameRoundRepository.findAllByAnnulledByCaseId(9L)).willReturn(listOf(round1))

        service.restoreAnnulledBy(9L)

        assertThat(round1.annulledByCaseId).isNull()
        verify(gameRoundRepository).liftAnnulment(9L)
        verify(gameRepository).updateSeriesScore("g1", white = 1, black = 1)
    }

    @Test
    fun `a free game's round is taken out the same way`() {
        series(bet = BigDecimal.ZERO)

        assertThat(service.annulWonBy(9L, "g1", 1, "alice")).isTrue()
        assertThat(round1.annulledByCaseId).isEqualTo(9L)
    }

    @Test
    fun `a round the accused did not win stays counted`() {
        series()

        assertThat(service.annulWonBy(9L, "g1", 2, "alice")).isFalse()

        assertThat(round2.annulledByCaseId).isNull()
        verify(gameRepository, never()).updateSeriesScore(anyString(), anyInt(), anyInt())
    }

    @Test
    fun `a drawn or voided round has no winner to take it from`() {
        val game = game()
        val drawn = round(game, 1, GameStatus.DRAW, null)
        val voided = round(game, 2, GameStatus.CANCEL, GameSide.WHITE)

        given(gameRoundRepository.findByGameIdAndNumber("g1", 1)).willReturn(drawn)
        given(gameRoundRepository.findByGameIdAndNumber("g1", 2)).willReturn(voided)

        assertThat(service.annulWonBy(9L, "g1", 1, "alice")).isFalse()
        assertThat(service.annulWonBy(9L, "g1", 2, "alice")).isFalse()
    }

    @Test
    fun `a round another case already took out keeps that case's mark`() {
        series()
        round1.annulledByCaseId = 5L

        assertThat(service.annulWonBy(9L, "g1", 1, "alice")).isFalse()
        assertThat(round1.annulledByCaseId).isEqualTo(5L)
    }

    @Test
    fun `a round another verdict marked since it was read is left to that verdict`() {
        series()
        given(gameRoundRepository.markAnnulled(9L, "g1", 1)).willReturn(0)

        assertThat(service.annulWonBy(9L, "g1", 1, "alice")).isFalse()

        assertThat(round1.annulledByCaseId).isNull()
        verify(gameRepository, never()).updateSeriesScore(anyString(), anyInt(), anyInt())
    }

    @Test
    fun `the cached frame of the game is dropped, so the next one carries the new score`() {
        series()

        service.annulWonBy(9L, "g1", 1, "alice")

        verify(cache).evict("g1")
    }

    @Test
    fun `an overturn names the rounds it put back`() {
        series()
        round1.annulledByCaseId = 9L
        given(gameRoundRepository.findAllByAnnulledByCaseId(9L)).willReturn(listOf(round1))

        assertThat(service.restoreAnnulledBy(9L)).containsExactly(GameRoundId("g1", 1))
    }
}
