package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.util.Optional


class SeoGameAdapterTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val gameTableService = mock(GameTableService::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val adapter = SeoGameAdapter(gameRepository, gameRoundRepository, gameTableService)

    private fun user(nick: String) = User(email = "$nick@x", nickname = nick, roles = listOf(UserRole.USER))

    private fun lobby(bet: BigDecimal, white: User?, black: User?) = LobbyGame(
        bet = bet,
        time = 300_000,
        timeIncrement = 0,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        whitePlayer = white,
        blackPlayer = black,
        creatorNickname = "white",
        type = GameType.PUBLIC,
        creator = white ?: user("white"),
    )

    private fun game(bet: BigDecimal, status: GameStatus, winner: GameSide?) = Game(
        id = "g1",
        lobby = lobby(bet, user("white"), user("black")),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = status,
        whitePlayerNickname = "white",
        blackPlayerNickname = "black",
        winnerSide = winner,
        sans = "e4 e5",
    )

    @Test
    fun `rated finished white win maps to 1-0 and derived speed`() {
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(BigDecimal.TEN, GameStatus.FINISH, GameSide.WHITE)))

        val summary = adapter.summaryById("g1")!!

        assertThat(summary.resultText).isEqualTo("1-0")
        assertThat(summary.rated).isTrue()
        assertThat(summary.finished).isTrue()
        assertThat(summary.speed).isEqualTo(Speed.BLITZ)
        assertThat(summary.sans).isEqualTo("e4 e5")
    }

    @Test
    fun `a draw maps to the half-half result`() {
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(BigDecimal.TEN, GameStatus.DRAW, null)))

        assertThat(adapter.summaryById("g1")!!.resultText).isEqualTo("½-½")
    }

    @Test
    fun `a zero-bet game is not rated`() {
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(BigDecimal.ZERO, GameStatus.FINISH, GameSide.WHITE)))

        assertThat(adapter.summaryById("g1")!!.rated).isFalse()
    }

    @Test
    fun `an in-progress game is not finished and has an open result`() {
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(BigDecimal.TEN, GameStatus.PROGRESS, null)))

        val summary = adapter.summaryById("g1")!!

        assertThat(summary.finished).isFalse()
        assertThat(summary.resultText).isEqualTo("*")
    }

    @Test
    fun `a missing game returns null`() {
        given(gameRepository.findById("nope")).willReturn(Optional.empty())
        given(gameTableService.openTableOf("nope")).willReturn(null)

        assertThat(adapter.summaryById("nope")).isNull()
    }

    @Test
    fun `an open table is described instead of reported missing`() {
        given(gameRepository.findById("g1")).willReturn(Optional.empty())
        given(gameTableService.openTableOf("g1"))
            .willReturn(lobby(BigDecimal.TEN, user("white"), null))

        val summary = adapter.summaryById("g1")!!

        assertThat(summary.waiting).isTrue()
        assertThat(summary.whiteNickname).isEqualTo("white")
        assertThat(summary.blackNickname).isNull()
        assertThat(summary.resultText).isEqualTo("*")
        assertThat(summary.finished).isFalse()
        assertThat(summary.stake).isEqualByComparingTo(BigDecimal.TEN)
        assertThat(summary.speed).isEqualTo(Speed.BLITZ)
    }

    @Test
    fun `an open table is never rated, so it never reaches the index`() {
        given(gameRepository.findById("g1")).willReturn(Optional.empty())
        given(gameTableService.openTableOf("g1"))
            .willReturn(lobby(BigDecimal.TEN, user("white"), null))

        assertThat(adapter.summaryById("g1")!!.rated).isFalse()
    }

    @Test
    fun `a creator who took black is described from the black seat`() {
        given(gameRepository.findById("g1")).willReturn(Optional.empty())
        given(gameTableService.openTableOf("g1"))
            .willReturn(lobby(BigDecimal.TEN, null, user("black")))

        val summary = adapter.summaryById("g1")!!

        assertThat(summary.whiteNickname).isNull()
        assertThat(summary.blackNickname).isEqualTo("black")
    }

    @Test
    fun `a started game is not reported as waiting`() {
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(BigDecimal.TEN, GameStatus.PROGRESS, null)))

        assertThat(adapter.summaryById("g1")!!.waiting).isFalse()
    }

    private fun round(
        number: Int,
        status: GameStatus,
        winner: GameSide?,
        white: String,
        black: String,
        sans: String,
    ) = GameRound(
        game = game(BigDecimal.TEN, GameStatus.START, null),
        number = number,
        status = status,
        winnerSide = winner,
        whitePlayerNickname = white,
        blackPlayerNickname = black,
        sans = sans,
    )

    @Test
    fun `a series in its next round is described by the round it last finished`() {
        // EG-490: the row is round 3 being played, so "*" and round 3's seats;
        // round 2 is the last result, played with the colours the other way.
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(BigDecimal.TEN, GameStatus.PROGRESS, null)))
        given(gameRoundRepository.findFirstByGameIdAndStatusInOrderByNumberDesc("g1", GameStatus.FINISHED))
            .willReturn(round(2, GameStatus.RESIGN, GameSide.WHITE, white = "black", black = "white", sans = "d4 d5"))

        val summary = adapter.summaryById("g1")!!

        assertThat(summary.finished).isTrue()
        assertThat(summary.resultText).isEqualTo("1-0")
        assertThat(summary.whiteNickname).isEqualTo("black")
        assertThat(summary.blackNickname).isEqualTo("white")
        assertThat(summary.sans).isEqualTo("d4 d5")
    }

    @Test
    fun `a series whose last round was voided keeps the result it had`() {
        given(gameRepository.findById("g1"))
            .willReturn(Optional.of(game(BigDecimal.TEN, GameStatus.CANCEL, null)))
        given(gameRoundRepository.findFirstByGameIdAndStatusInOrderByNumberDesc("g1", GameStatus.FINISHED))
            .willReturn(round(1, GameStatus.DRAW, null, white = "white", black = "black", sans = "e4 e5"))

        val summary = adapter.summaryById("g1")!!

        assertThat(summary.finished).isTrue()
        assertThat(summary.resultText).isEqualTo("½-½")
    }
}
