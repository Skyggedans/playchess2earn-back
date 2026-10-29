package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus

/**
 * Who may open a game's recording (EG-639).
 *
 * A recording carries the players' cameras and, with Full capture, their
 * screens. It used to be handed to anyone who knew the game id. Now it opens
 * to an administrator, or to a reviewer seated on an open case about that game
 * and round — which only the tribunal can say, through [RecordingReviewPort].
 * Being a moderator is not enough: the role is self-serve.
 */
class RecordingAccessTest {
    private val review = mock(RecordingReviewPort::class.java)

    private val access = RecordingAccess(review)

    private fun viewer(
        nickname: String,
        vararg roles: UserRole,
    ): UserPrincipal = UserPrincipal(User(id = 1, email = "$nickname@pc2e.local", nickname = nickname, roles = roles.toList()))

    private fun assertRefused(viewer: UserPrincipal) {
        assertThatThrownBy { access.requireMayView(viewer, "g1", 2) }
            .isInstanceOfSatisfying(LiveKitException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
            }
    }

    @Test
    fun `an admin may open any recording`() {
        val admin = viewer("staff", UserRole.USER, UserRole.ADMIN)

        assertThatCode { access.requireMayView(admin, "g1", 2) }.doesNotThrowAnyException()

        verify(review, never()).sitsOnOpenPanel(anyString(), anyString(), anyInt())
    }

    @Test
    fun `a reviewer on the open panel may open it`() {
        given(review.sitsOnOpenPanel("reviewer", "g1", 2)).willReturn(true)

        val reviewer = viewer("reviewer", UserRole.USER, UserRole.MODERATOR)

        assertThatCode { access.requireMayView(reviewer, "g1", 2) }.doesNotThrowAnyException()
    }

    @Test
    fun `a moderator off the panel is refused`() {
        given(review.sitsOnOpenPanel("bystander", "g1", 2)).willReturn(false)

        assertRefused(viewer("bystander", UserRole.USER, UserRole.MODERATOR))

        // Refused because the tribunal said no, not because nobody is let in.
        verify(review).sitsOnOpenPanel("bystander", "g1", 2)
    }

    @Test
    fun `a player of the game is refused`() {
        // Playing the game opens nothing: the footage is of both players.
        given(review.sitsOnOpenPanel("white", "g1", 2)).willReturn(false)

        assertRefused(viewer("white", UserRole.USER))
    }

    @Test
    fun `a panelist of a case that has resolved is refused`() {
        // Whether a resolved case still lets its panel in is the tribunal's
        // call, and it is pinned where it is made: RecordingReviewAdapterTest,
        // `a panelist of a case that has resolved may no longer see`. Here the
        // port's no only has to reach the panelist as a 403.
        given(review.sitsOnOpenPanel("reviewer", "g1", 2)).willReturn(false)

        assertRefused(viewer("reviewer", UserRole.USER, UserRole.MODERATOR))
    }
}
