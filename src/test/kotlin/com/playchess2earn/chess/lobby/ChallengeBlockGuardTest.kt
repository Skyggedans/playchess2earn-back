package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserBlockProvider
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus

/**
 * A direct challenge across a block (EG-734).
 *
 * Checked before the board is created, so no stake is frozen and no invite is
 * sent for a challenge its target has said they do not want.
 */
class ChallengeBlockGuardTest {
    private val users = mock(UserRepository::class.java)
    private val blocks = mock(UserBlockProvider::class.java)

    private val guard = ChallengeBlockGuard(users, blocks)

    private fun user(
        id: Long,
        nickname: String,
    ) = User(id = id, email = "$nickname@example.test", nickname = nickname, roles = listOf(UserRole.USER))

    private val me = user(1L, "me")

    @Test
    fun `a player who blocked the challenger is not challenged`() {
        given(users.findByNickname("them")).willReturn(user(2L, "them"))
        given(blocks.hasBlocked(blockerId = 2L, userId = 1L)).willReturn(true)

        assertThatThrownBy { guard.requireMayChallenge(me, "them") }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN) }
    }

    @Test
    fun `a challenger does not challenge somebody they blocked either`() {
        given(users.findByNickname("them")).willReturn(user(2L, "them"))
        given(blocks.hasBlocked(blockerId = 1L, userId = 2L)).willReturn(true)

        assertThatThrownBy { guard.requireMayChallenge(me, "them") }
            .isInstanceOfSatisfying(ApiException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN) }
    }

    @Test
    fun `with no block, an open board, or a name nobody has, the guard stands aside`() {
        given(users.findByNickname("them")).willReturn(user(2L, "them"))

        assertThatCode { guard.requireMayChallenge(me, "them") }.doesNotThrowAnyException()
        assertThatCode { guard.requireMayChallenge(me, null) }.doesNotThrowAnyException()
        // An unknown name is the creation's own error to report, not this guard's.
        assertThatCode { guard.requireMayChallenge(me, "nobody") }.doesNotThrowAnyException()
    }
}
