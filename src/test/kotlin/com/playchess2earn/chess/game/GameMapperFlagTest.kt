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
import org.mockito.Mockito.mock
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.test.util.ReflectionTestUtils
import java.math.BigDecimal

/**
 * What a frame says about a clock that has run out before the sweep settled it
 * (EG-516).
 *
 * The frame carries the clock on move as what is left at the moment it is
 * built. Once that was nothing, it carried the time stored on the last ply
 * instead -- the whole of it -- so an evaluation frame, an offer's frame or a
 * snapshot built between the flag and the sweep showed the flagged player a
 * full clock, and they moved straight into a refusal. A clock that has run
 * out reads zero.
 */
class GameMapperFlagTest {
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
                GameFrameSettings(MoneyProperties(), GameDisconnectProperties(), GameFirstMoveProperties()),
            )
            // No wall: Mockito answers a Duration with zero.
            ReflectionTestUtils.setField(it, "maintenanceDowntime", MaintenanceDowntime(mock(MaintenanceStatePort::class.java)))
        }

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    @Test
    fun `a clock on move that has run out reads zero, not the time on the last ply`() {
        // White had 3 s when black replied 10 s ago.
        val frame = mapper.mapToStompDto(playing(lastMoveAgoMs = 10_000, whiteTime = 3_000))

        assertThat(frame.whitePlayerTime).isZero()
        assertThat(frame.blackPlayerTime).isEqualTo(180_000)
    }

    @Test
    fun `a clock on move with time left reads what is left`() {
        val frame = mapper.mapToStompDto(playing(lastMoveAgoMs = 10_000, whiteTime = 60_000))

        assertThat(frame.whitePlayerTime).isBetween(50_000 - TICK, 50_000)
    }

    /** 1.e4 e5, black's move made [lastMoveAgoMs] ago, white to move with [whiteTime] stored. */
    private fun playing(
        lastMoveAgoMs: Long,
        whiteTime: Int,
    ): Game {
        val lastMoveAt = System.currentTimeMillis() - lastMoveAgoMs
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
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
                whitePlayerTime = whiteTime,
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
                        whitePlayerTime = whiteTime,
                        blackPlayerTime = 180_000,
                    )
                },
        )
    }

    companion object {
        /** What a test may take between building the board and the mapper reading the clock. */
        private const val TICK = 1_000
    }
}
