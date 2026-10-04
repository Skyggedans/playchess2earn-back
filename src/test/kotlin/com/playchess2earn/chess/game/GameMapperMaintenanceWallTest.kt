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
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.test.util.ReflectionTestUtils
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * What a frame says about the clocks after the maintenance wall (EG-505).
 *
 * The frame carries the clock on move as what is left at the moment it is
 * built, and a client counts down from there. Behind the wall that clock
 * stood still, so the frame leaves the wall's time out: the side to move reads
 * what it had when the wall went up, and the first move due is put back by as
 * much as the wall took of its window.
 */
class GameMapperMaintenanceWallTest {
    private val maintenanceState = mock(MaintenanceStatePort::class.java)

    private val mapper =
        GameMapperImpl(
            LobbyMapperImpl(UserMapperImpl()).also {
                ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java))
            },
            GameMoveMapperImpl(),
        ).also {
            ReflectionTestUtils.setField(
                it,
                "frameSettings",
                GameFrameSettings(MoneyProperties(), GameDisconnectProperties(), GameFirstMoveProperties(timeout = WINDOW)),
            )
            ReflectionTestUtils.setField(it, "maintenanceDowntime", MaintenanceDowntime(maintenanceState))
        }

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    @Test
    fun `after the wall the side to move reads the time it had when the wall went up`() {
        // Black moved 100 s ago; the wall took 90 s of them: white has thought
        // for 10 s of its 180.
        val lastMoveAt = System.currentTimeMillis() - 100_000

        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(Duration.ofSeconds(90))

        val frame = mapper.mapToStompDto(playing(lastMoveAt))

        assertThat(frame.whitePlayerTime).isBetween(170_000 - TICK, 170_000)
        assertThat(frame.blackPlayerTime).isEqualTo(180_000)

        val from = ArgumentCaptor.forClass(Instant::class.java)

        verify(maintenanceState).downtimeBetween(nn(from.capture()), nn(any()))
        assertThat(from.value).isEqualTo(Instant.ofEpochMilli(lastMoveAt))
    }

    @Test
    fun `the first move due is put back by what the wall took of its window`() {
        val deadline = Date(System.currentTimeMillis() - 5_000)

        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(Duration.ofSeconds(20))

        val frame = mapper.mapToStompDto(awaitingFirstMove(deadline))

        assertThat(frame.firstMoveDueAt).isEqualTo(deadline.time + 20_000)

        val from = ArgumentCaptor.forClass(Instant::class.java)

        verify(maintenanceState).downtimeBetween(nn(from.capture()), nn(any()))
        assertThat(from.value).isEqualTo(Instant.ofEpochMilli(deadline.time - WINDOW.toMillis()))
    }

    private fun lobby() =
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
        )

    private fun awaitingFirstMove(deadline: Date) =
        Game(
            id = "g1",
            lobby = lobby(),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = GameStatus.START,
            currentSide = GameSide.WHITE,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
            whitePlayerTime = 180_000,
            blackPlayerTime = 180_000,
            firstMoveDeadline = deadline,
        )

    /** 1.e4 e5, black's move made at [lastMoveAt], white to move. */
    private fun playing(lastMoveAt: Long): Game {
        val game =
            Game(
                id = "g1",
                lobby = lobby(),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
                currentSide = GameSide.WHITE,
                sans = "e4 e5",
                halfMoves = 2,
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

    companion object {
        private val WINDOW: Duration = Duration.ofSeconds(30)

        /** What a test may take between reading the clock and the mapper reading it. */
        private const val TICK = 1_000
    }
}
