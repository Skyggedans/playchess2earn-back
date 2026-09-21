package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/**
 * The one rule that decides whether Glicko-2 runs — and, since it reached the
 * wire, what the profile calls a row.
 *
 * It was written twice: in full inside `GameService.settleRating`, and as half
 * of itself (`stake > 0`) in the Flutter client. So a free tournament game was
 * rated by the server and labelled casual by the profile, which then hid the
 * rating change it had genuinely earned.
 */
class LobbyRatedTest {

    private fun lobby(bet: String, type: GameType) = LobbyGame(
        id = "g1",
        bet = BigDecimal(bet),
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        creatorNickname = "alice",
        type = type,
        creator = User(
            id = 1,
            email = "alice@test",
            nickname = "alice",
            roles = listOf(UserRole.USER),
        ),
    )

    @Test
    fun `a staked game is rated`() {
        assertThat(lobby("5", GameType.PUBLIC).isRated).isTrue()
        assertThat(lobby("0.01", GameType.CHALLENGE).isRated).isTrue()
    }

    @Test
    @GameRule("GR-SCORE-07")
    fun `a free tournament game is rated too — the tournament holds the money`() {
        assertThat(lobby("0", GameType.TOURNAMENT).isRated).isTrue()
    }

    @Test
    fun `a free public or challenge game is casual`() {
        assertThat(lobby("0", GameType.PUBLIC).isRated).isFalse()
        assertThat(lobby("0", GameType.CHALLENGE).isRated).isFalse()
    }
}
