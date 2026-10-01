package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.test.util.ReflectionTestUtils
import java.math.BigDecimal
import java.time.Duration
import java.util.Date

/**
 * Both players see a countdown to the first move that is due (EG-492). The
 * frame carries the deadline as an instant, not a remainder -- `games_cache`
 * serves a frame long after it was built -- and the window beside it, so a
 * client whose clock is off never counts down from more than the window.
 */
class GameMapperFirstMoveTest {
    private val objectMapper = JacksonMapper().mapper()

    private fun mapper(firstMove: GameFirstMoveProperties = GameFirstMoveProperties(timeout = Duration.ofSeconds(30))) =
        GameMapperImpl(
            LobbyMapperImpl(UserMapperImpl()).also {
                ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java))
            },
            GameMoveMapperImpl(),
        ).also {
            ReflectionTestUtils.setField(
                it,
                "frameSettings",
                GameFrameSettings(MoneyProperties(), GameDisconnectProperties(), firstMove),
            )
        }

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    private fun board(deadline: Date?) =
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
            status = GameStatus.START,
            whitePlayerNickname = "alice",
            blackPlayerNickname = "bob",
            whitePlayerTime = 180_000,
            blackPlayerTime = 180_000,
            firstMoveDeadline = deadline,
        )

    @Test
    @GameRule("GR-CLOCK-08")
    fun `a round awaiting a first move frames its deadline and the window, on the wire as fmd and fmw`() {
        val frame = mapper().mapToStompDto(board(Date(DEADLINE)))
        val wire = objectMapper.readTree(objectMapper.writeValueAsString(mapper().mapToStompShortDto(frame)))

        assertThat(frame.firstMoveDueAt).isEqualTo(DEADLINE)
        assertThat(frame.firstMoveSeconds).isEqualTo(30L)
        // The terminal and move frames are short ones: the countdown has to
        // survive that mapping too.
        assertThat(wire["fmd"].asLong()).isEqualTo(DEADLINE)
        assertThat(wire["fmw"].asLong()).isEqualTo(30L)
    }

    @Test
    fun `a board with no first move due frames no deadline`() {
        val frame = mapper().mapToStompDto(board(deadline = null))

        assertThat(frame.firstMoveDueAt).isNull()
    }

    @Test
    fun `with the window switched off no frame carries one`() {
        val frame = mapper(GameFirstMoveProperties(enabled = false)).mapToStompDto(board(deadline = null))

        assertThat(frame.firstMoveSeconds).isNull()
    }

    private companion object {
        const val DEADLINE = 1_790_000_030_000L
    }
}
