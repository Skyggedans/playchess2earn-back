package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.test.util.ReflectionTestUtils
import java.math.BigDecimal
import java.time.Duration
import java.util.Optional

/**
 * The game card on the maintenance wall: "clocks frozen at {white} / {black}".
 *
 * The running-games list it comes from is cached as of the last move, so the
 * clock on move there still counts the time spent before the wall, and the
 * card used to send milliseconds to a client that reads seconds. It reads
 * the row again now, with the wall's time left out (EG-505): the clocks as
 * they stood when the platform went down, in seconds.
 */
class MaintenancePausedGameAdapterTest {
    private val runningGamesService = mock(RunningGamesService::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val maintenanceState = mock(MaintenanceStatePort::class.java)

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    /** Black moved 100 s ago and the wall went up 10 s later: white had 170 s left. */
    private val lastMoveAt = System.currentTimeMillis() - 100_000

    private fun mapper(maintenance: MaintenanceStatePort?) =
        GameMapperImpl(
            LobbyMapperImpl(UserMapperImpl()).also {
                ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java))
            },
            GameMoveMapperImpl(),
        ).also {
            ReflectionTestUtils.setField(it, "frameSettings", GameFrameSettings(MoneyProperties(), GameDisconnectProperties()))
            ReflectionTestUtils.setField(it, "maintenanceDowntime", maintenance?.let(::MaintenanceDowntime))
        }

    private val adapter = MaintenancePausedGameAdapter(runningGamesService, gameRepository, mapper(maintenanceState))

    /** The list's copy, as it was cached: mapped without the wall. */
    private val listed = mapper(null).mapToStompDto(board())

    @Test
    fun `the card shows the clocks as they stood when the wall went up, in seconds`() {
        given(runningGamesService.getRunningGames(1L)).willReturn(listOf(listed))
        given(gameRepository.findById("g1")).willReturn(Optional.of(board()))
        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(Duration.ofSeconds(90))

        val card = adapter.pausedGameOf(1L)!!

        assertThat(card.whiteClockSeconds).isBetween(169, 170)
        assertThat(card.blackClockSeconds).isEqualTo(180)
        assertThat(card.viewerSide).isEqualTo("WHITE")
        assertThat(card.opponentNickname).isEqualTo("bob")
    }

    @Test
    fun `a database that cannot answer still shows the game from the list, in seconds`() {
        // The config wall may be up because the database is what is being
        // worked on; the card falls back to what the cached list holds.
        given(runningGamesService.getRunningGames(1L)).willReturn(listOf(listed))
        given(gameRepository.findById("g1")).willThrow(IllegalStateException("db away"))

        val card = adapter.pausedGameOf(1L)!!

        // 180 s less the 100 s since black's move, as the list was built.
        assertThat(card.whiteClockSeconds).isBetween(79, 80)
        assertThat(card.blackClockSeconds).isEqualTo(180)
    }

    @Test
    fun `nothing running, no card`() {
        given(runningGamesService.getRunningGames(1L)).willReturn(emptyList())

        assertThat(adapter.pausedGameOf(1L)).isNull()
    }

    /** 1.e4 e5, black's move made at [lastMoveAt], white to move. */
    private fun board(): Game {
        val game =
            Game(
                id = "g1",
                lobby =
                    LobbyGame(
                        id = "g1",
                        bet = BigDecimal("10"),
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 180_000,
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
                status = GameStatus.PROGRESS,
                currentSide = GameSide.WHITE,
                sans = "e4 e5",
                halfMoves = 2,
                fullMoves = 2,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
                whitePlayerTime = 180_000,
                blackPlayerTime = 180_000,
            )

        return game.copy(
            allMoves =
                listOf("e2" to "e4", "e7" to "e5").mapIndexed { index, (from, to) ->
                    GameMove(
                        gameId = "g1",
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = from,
                        toSquare = to,
                        piece = 'P',
                        san = to,
                        uci = from + to,
                        side = if (index == 0) GameSide.WHITE else GameSide.BLACK,
                        time = if (index == 0) lastMoveAt - 5_000 else lastMoveAt,
                        whitePlayerTime = 180_000,
                        blackPlayerTime = 180_000,
                    )
                },
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
