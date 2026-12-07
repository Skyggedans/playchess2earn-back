package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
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
import java.math.BigDecimal

/**
 * A bot is always visibly a bot (EG-882). Every board frame — the one a
 * subscriber gets on `/topic/game/{id}`, and the live feed's and the Watch
 * listing's, which are the same shape — says which seat is a bot as
 * `whiteIsBot` / `blackIsBot`, beside the `bt` the seats' own users carry.
 */
class GameMapperBotFlagTest {
    private val objectMapper = JacksonMapper().mapper()

    private val mapper =
        GameMapperImpl(
            LobbyMapperImpl(UserMapperImpl()),
            GameMoveMapperImpl(),
        )

    private val zoe = User(id = 1L, email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER))
    private val knight =
        User(id = 2L, email = "bot_knight@bots.invalid", nickname = "bot_knight", roles = listOf(UserRole.USER, UserRole.BOT))

    private fun board(
        white: User,
        black: User,
    ) = Game(
        id = "g1",
        lobby =
            LobbyGame(
                id = "g1",
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.LIMITED,
                time = 300_000,
                timeIncrement = 3_000,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.WHITE,
                creatorNickname = white.nickname,
                type = GameType.CHALLENGE,
                creator = white,
                whitePlayer = white,
                blackPlayer = black,
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = GameStatus.START,
        whitePlayerNickname = white.nickname,
        blackPlayerNickname = black.nickname,
    )

    @Test
    fun `the frame names the bot's seat and not the human's`() {
        val frame = objectMapper.readTree(objectMapper.writeValueAsString(mapper.mapToStompDto(board(zoe, knight))))

        assertThat(frame["whiteIsBot"].asBoolean()).isFalse()
        assertThat(frame["blackIsBot"].asBoolean()).isTrue()
        assertThat(frame["l"]["bp"]["bt"].asBoolean()).isTrue()
        assertThat(frame["l"]["wp"].has("bt")).isFalse()
    }

    @Test
    fun `a showcase frame names both seats`() {
        val master =
            User(id = 3L, email = "bot_master@bots.invalid", nickname = "bot_master", roles = listOf(UserRole.USER, UserRole.BOT))
        val frame = mapper.mapToStompDto(board(knight, master))

        assertThat(frame.whiteIsBot).isTrue()
        assertThat(frame.blackIsBot).isTrue()
    }
}
