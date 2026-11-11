package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.tournament.dto.TournamentStandingsStompDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.security.core.Authentication

/**
 * Telling an open tournament page that the field changed (EG-724).
 *
 * The scoreboard frame was published when a result landed and at the arena's
 * own turns, never when somebody registered or left. A page left open on an
 * upcoming tournament therefore showed the field it was loaded with until it
 * was reloaded. The frame goes out after the service returns, which is after
 * its transaction commits, so the count it carries includes the change.
 *
 * And it goes out from the controller, with no transaction around it (EG-735).
 * The first version asked `TournamentQueryService.publishSnapshot` to do it:
 * that service is read-only as a class, the controller has no transaction of
 * its own, and an event published inside a read-only transaction makes the
 * publication registry write a row Postgres refuses — so the join was
 * committed and the request answered 500. The read-only service reads the
 * frame; the controller hands it to the broadcaster.
 */
class TournamentRegistrationBroadcastTest {
    private val anna = User(id = 7L, email = "anna@example.com", nickname = "anna", roles = listOf(UserRole.USER), enabled = true)

    private val authentication = mock(Authentication::class.java)

    private val tournamentService = mock(TournamentService::class.java)

    private val queryService = mock(TournamentQueryService::class.java)

    private val userService = mock(UserService::class.java)

    private val broadcaster = mock(TournamentBroadcaster::class.java)

    private val frame = mock(TournamentStandingsStompDto::class.java)

    private val controller =
        TournamentController(tournamentService, queryService, userService, mock(TournamentVisitService::class.java), broadcaster)

    @Test
    fun `a registration is followed by a scoreboard frame, published outside the read-only service`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(anna)
        given(queryService.snapshotOf(TOURNAMENT_ID)).willReturn(frame)

        val _ = runCatching { controller.join(authentication, TOURNAMENT_ID, null) }

        val order = inOrder(tournamentService, queryService, broadcaster)
        order.verify(tournamentService).join(anna, TOURNAMENT_ID, null)
        order.verify(queryService).snapshotOf(TOURNAMENT_ID)
        order.verify(broadcaster).publishStandings(frame)

        verify(queryService, never()).publishSnapshot(TOURNAMENT_ID)
    }

    @Test
    fun `leaving is followed by a scoreboard frame, published outside the read-only service`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(anna)
        given(queryService.snapshotOf(TOURNAMENT_ID)).willReturn(frame)

        val _ = runCatching { controller.leave(authentication, TOURNAMENT_ID) }

        val order = inOrder(tournamentService, queryService, broadcaster)
        order.verify(tournamentService).leave(anna, TOURNAMENT_ID)
        order.verify(queryService).snapshotOf(TOURNAMENT_ID)
        order.verify(broadcaster).publishStandings(frame)

        verify(queryService, never()).publishSnapshot(TOURNAMENT_ID)
    }

    @Test
    fun `a tournament that is gone publishes nothing and breaks nothing`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(anna)
        given(queryService.snapshotOf(TOURNAMENT_ID)).willReturn(null)

        val _ = runCatching { controller.leave(authentication, TOURNAMENT_ID) }

        verifyNoInteractions(broadcaster)
    }

    private companion object {
        const val TOURNAMENT_ID = "tourney000001"
    }
}
