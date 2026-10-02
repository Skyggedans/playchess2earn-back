package com.playchess2earn.chess.seo

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameTableService
import com.playchess2earn.chess.game.SeoGameAdapter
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
 * The shell as nginx actually assembles it, with the real adapter behind the
 * real service -- the piece the per-class tests each leave to the other.
 *
 * What is under test is the shape of a shared invite link: the waiting room
 * hands out `/{gameId}` for a table with no `games` row, and every unit in this
 * chain used to answer "no such game" for it.
 */
class SeoOpenTableWiringTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val userProvider = mock(SeoUserProvider::class.java)
    private val sponsorProvider = mock(SeoSponsorProvider::class.java)

    private val service = SeoService(
        userProvider,
        SeoGameAdapter(gameRepository, mock(GameRoundRepository::class.java), GameTableService(gameRepository, lobbyRepository)),
        sponsorProvider,
        "https://playchess2earn.com",
    )

    private fun openTable() = LobbyGame(
        id = "aZ9K2mQ7",
        bet = BigDecimal("2.50"),
        time = 300_000,
        timeIncrement = 0,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = true,
        side = GameSideSelection.WHITE,
        whitePlayer = User(email = "w@x", nickname = "winged004", roles = listOf(UserRole.USER)),
        blackPlayer = null,
        status = LobbyGameStatus.WAIT,
        creatorNickname = "winged004",
        type = GameType.PUBLIC,
        creator = User(email = "w@x", nickname = "winged004", roles = listOf(UserRole.USER)),
    )

    private fun headOf(path: String): String {
        given(gameRepository.findById("aZ9K2mQ7")).willReturn(Optional.empty())
        given(lobbyRepository.findById("aZ9K2mQ7")).willReturn(Optional.of(openTable()))

        return service.renderHead(path)
    }

    @Test
    fun `a shared invite link previews as an invitation`() {
        val head = headOf("/aZ9K2mQ7")

        assertThat(head).contains("winged004 is waiting for an opponent")
        assertThat(head).contains("2.5 USDT")
        assertThat(head).doesNotContain("Game not found")
        assertThat(head).doesNotContain("does not exist")
    }

    @Test
    fun `an open table is still kept out of the index`() {
        assertThat(headOf("/aZ9K2mQ7")).contains("noindex")
    }

    @Test
    fun `the body invites rather than reporting a result`() {
        given(gameRepository.findById("aZ9K2mQ7")).willReturn(Optional.empty())
        given(lobbyRepository.findById("aZ9K2mQ7")).willReturn(Optional.of(openTable()))

        val body = service.renderBody("/aZ9K2mQ7")

        assertThat(body).contains("winged004 is waiting for an opponent")
        assertThat(body).contains("""href="/@winged004"""")
    }

    @Test
    fun `an id that is nothing at all is still not found`() {
        given(gameRepository.findById("nosuchid")).willReturn(Optional.empty())
        given(lobbyRepository.findById("nosuchid")).willReturn(Optional.empty())

        assertThat(service.renderHead("/nosuchid")).contains("Game not found")
    }
}
