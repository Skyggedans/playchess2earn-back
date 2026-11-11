package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.springframework.security.core.Authentication

/**
 * Telling an open tournament page that the field changed (EG-724).
 *
 * The scoreboard frame was published when a result landed and at the arena's
 * own turns, never when somebody registered or left. A page left open on an
 * upcoming tournament therefore showed the field it was loaded with until it
 * was reloaded. The frame goes out after the service returns, which is after
 * its transaction commits, so the count it carries includes the change.
 */
class TournamentRegistrationBroadcastTest {
    private val anna = User(id = 7L, email = "anna@example.com", nickname = "anna", roles = listOf(UserRole.USER), enabled = true)

    private val authentication = mock(Authentication::class.java)

    private val tournamentService = mock(TournamentService::class.java)

    private val queryService = mock(TournamentQueryService::class.java)

    private val userService = mock(UserService::class.java)

    private val controller =
        TournamentController(tournamentService, queryService, userService, mock(TournamentVisitService::class.java))

    @Test
    fun `a registration is followed by a scoreboard frame`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(anna)

        runCatching { controller.join(authentication, TOURNAMENT_ID, null) }

        val order = inOrder(tournamentService, queryService)
        order.verify(tournamentService).join(anna, TOURNAMENT_ID, null)
        order.verify(queryService).publishSnapshot(TOURNAMENT_ID)
    }

    @Test
    fun `leaving is followed by a scoreboard frame`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(anna)

        runCatching { controller.leave(authentication, TOURNAMENT_ID) }

        val order = inOrder(tournamentService, queryService)
        order.verify(tournamentService).leave(anna, TOURNAMENT_ID)
        order.verify(queryService).publishSnapshot(TOURNAMENT_ID)
    }

    private companion object {
        const val TOURNAMENT_ID = "tourney000001"
    }
}
