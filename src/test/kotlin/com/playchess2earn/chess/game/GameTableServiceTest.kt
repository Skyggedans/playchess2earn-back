package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.util.Optional


/**
 * A table waiting for an opponent has no `games` row -- it is still a lobby
 * entry. Everything that used to load `games` to find out who is at a table
 * therefore treated an open table as nonexistent, which is what this resolves.
 */
class GameTableServiceTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val service = GameTableService(gameRepository, lobbyRepository)

    private fun user(nick: String) = User(email = "$nick@x", nickname = nick, roles = listOf(UserRole.USER))

    private fun lobby(
        white: User?,
        black: User?,
        status: LobbyGameStatus = LobbyGameStatus.WAIT,
        recordable: Boolean = true,
    ) = LobbyGame(
        id = "g1",
        bet = BigDecimal.TEN,
        time = 300_000,
        timeIncrement = 0,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = recordable,
        side = GameSideSelection.RANDOM,
        whitePlayer = white,
        blackPlayer = black,
        status = status,
        creatorNickname = white?.nickname ?: "black",
        type = GameType.PUBLIC,
        creator = white ?: user("black"),
    )

    private fun game(recordable: Boolean = true) = Game(
        id = "g1",
        lobby = lobby(user("white"), user("black"), LobbyGameStatus.ACCEPTED, recordable),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = GameStatus.START,
        whitePlayerNickname = "white",
        blackPlayerNickname = "black",
    )

    @Test
    fun `a started game reports both seats and is not waiting`() {
        given(gameRepository.findById("g1")).willReturn(Optional.of(game()))

        val seats = service.seatsOf("g1")!!

        assertThat(seats.whiteNickname).isEqualTo("white")
        assertThat(seats.blackNickname).isEqualTo("black")
        assertThat(seats.isWaiting).isFalse()
        assertThat(seats.recordable).isTrue()
    }

    @Test
    fun `an open table reports the seated creator, an empty seat and waiting`() {
        given(gameRepository.findById("g1")).willReturn(Optional.empty())
        given(lobbyRepository.findById("g1")).willReturn(Optional.of(lobby(user("white"), null)))

        val seats = service.seatsOf("g1")!!

        assertThat(seats.whiteNickname).isEqualTo("white")
        assertThat(seats.blackNickname).isNull()
        assertThat(seats.isWaiting).isTrue()
    }

    @Test
    fun `a creator who took black is found on the black seat`() {
        given(gameRepository.findById("g1")).willReturn(Optional.empty())
        given(lobbyRepository.findById("g1")).willReturn(Optional.of(lobby(null, user("black"))))

        val seats = service.seatsOf("g1")!!

        assertThat(seats.whiteNickname).isNull()
        assertThat(seats.blackNickname).isEqualTo("black")
    }

    @Test
    fun `recordable is read from the lobby while waiting`() {
        given(gameRepository.findById("g1")).willReturn(Optional.empty())
        given(lobbyRepository.findById("g1"))
            .willReturn(Optional.of(lobby(user("white"), null, recordable = false)))

        assertThat(service.seatsOf("g1")!!.recordable).isFalse()
    }

    @Test
    fun `a lobby entry that is no longer open is not a table`() {
        given(gameRepository.findById("g1")).willReturn(Optional.empty())
        given(lobbyRepository.findById("g1"))
            .willReturn(Optional.of(lobby(user("white"), null, LobbyGameStatus.CANCELED)))

        assertThat(service.seatsOf("g1")).isNull()
        assertThat(service.openTableOf("g1")).isNull()
    }

    @Test
    fun `an unknown id is not a table`() {
        given(gameRepository.findById("nope")).willReturn(Optional.empty())
        given(lobbyRepository.findById("nope")).willReturn(Optional.empty())

        assertThat(service.seatsOf("nope")).isNull()
    }

    @Test
    fun `openTableOf stops reporting a table once its game exists`() {
        given(lobbyRepository.findById("g1"))
            .willReturn(Optional.of(lobby(user("white"), user("black"), LobbyGameStatus.ACCEPTED)))

        assertThat(service.openTableOf("g1")).isNull()
    }
}
