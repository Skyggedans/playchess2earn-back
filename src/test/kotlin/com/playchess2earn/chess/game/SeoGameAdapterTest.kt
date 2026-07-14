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
    private val adapter = SeoGameAdapter(gameRepository)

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

        assertThat(adapter.summaryById("nope")).isNull()
    }
}
