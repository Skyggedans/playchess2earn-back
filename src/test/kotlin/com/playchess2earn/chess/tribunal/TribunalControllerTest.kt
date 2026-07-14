package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.tribunal.dto.CastVoteRequest
import com.playchess2earn.chess.tribunal.dto.EligibilityDto
import com.playchess2earn.chess.tribunal.dto.TribunalModeratorStatusDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.security.core.Authentication


class TribunalControllerTest {

    private val tribunalService = mock(TribunalService::class.java)
    private val queryService = mock(TribunalQueryService::class.java)
    private val moderatorService = mock(TribunalModeratorService::class.java)
    private val userService = mock(UserService::class.java)
    private val controller = TribunalController(tribunalService, queryService, moderatorService, userService)

    private fun user(id: Long, nickname: String) =
        User(id = id, email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    @Test
    fun openCasesDelegatesWithoutAViewerWhenAnonymous() {
        given(queryService.openCases(null)).willReturn(emptyList())

        assertThat(controller.openCases(null)).isEmpty()
        verify(queryService).openCases(null)
    }

    @Test
    fun voteDelegatesWithTheCallerNickname() {
        val auth = mock(Authentication::class.java)
        given(userService.getAuthenticatedUser(auth)).willReturn(user(1L, "mod"))

        controller.vote(auth, 5L, CastVoteRequest(VoteChoice.GUILTY, "a valid written rationale here"))

        verify(tribunalService).castVote("mod", 5L, VoteChoice.GUILTY, "a valid written rationale here")
    }

    @Test
    fun becomeModeratorGrantsThenReturnsStatus() {
        val auth = mock(Authentication::class.java)
        given(userService.getAuthenticatedUser(auth)).willReturn(user(9L, "cand"))
        given(queryService.moderatorStatus(9L)).willReturn(
            TribunalModeratorStatusDto(true, 90, 3, EligibilityDto(95, 90, 600, 500, 12, 6, true)),
        )

        val dto = controller.becomeModerator(auth)

        verify(moderatorService).becomeModerator(9L)
        assertThat(dto.isModerator).isTrue()
    }
}
