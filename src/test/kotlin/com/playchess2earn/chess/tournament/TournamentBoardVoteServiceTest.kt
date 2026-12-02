package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * "Who wins?" — the crowd's call on a live tournament board (EG-870).
 *
 * An opinion and nothing more: no stake, no reward. One per account per board,
 * kept for as long as the board is played, its tally pushed to everyone on the
 * arena's page. The two people at the board are the one crowd that may not
 * vote on it.
 */
class TournamentBoardVoteServiceTest {
    private val pairings = mock(TournamentPairingRepository::class.java)
    private val votes = mock(TournamentBoardVoteRepository::class.java)
    private val events = mock(ApplicationEventPublisher::class.java)

    private val service = TournamentBoardVoteService(pairings, votes, events)

    @Test
    fun `a vote on a board in play is counted, and the new tally goes to everyone watching`() {
        given(pairings.findByGameId(GAME)).willReturn(pairing())
        given(votes.tally(listOf(GAME))).willReturn(listOf(row(TournamentBoardVotePick.WHITE, 3), row(TournamentBoardVotePick.DRAW, 1)))
        given(votes.findPicks(VOTER, listOf(GAME))).willReturn(listOf(mine(TournamentBoardVotePick.WHITE)))
        given(votes.castVote(ID, GAME, VOTER, "WHITE")).willReturn(1)

        val result = service.vote(VOTER, ID, GAME, TournamentBoardVotePick.WHITE)

        verify(votes).castVote(ID, GAME, VOTER, "WHITE")
        assertThat(result).isEqualTo(TournamentBoardVoteDto(GAME, white = 3, draw = 1, black = 0, mine = TournamentBoardVotePick.WHITE))

        val sent = ArgumentCaptor.forClass(StompSendEvent::class.java)

        verify(events).publishEvent(nn(sent.capture()))

        assertThat(sent.value.destination).isEqualTo("/topic/tournament/$ID/votes")
        // The topic is public, so the frame carries the counts and nobody's pick.
        assertThat(sent.value.payload).isEqualTo(TournamentBoardVoteStompDto(GAME, white = 3, draw = 1, black = 0))
    }

    @Test
    fun `a second vote keeps the first pick, which is what the answer reports`() {
        given(pairings.findByGameId(GAME)).willReturn(pairing())
        given(votes.tally(listOf(GAME))).willReturn(listOf(row(TournamentBoardVotePick.BLACK, 1)))
        given(votes.findPicks(VOTER, listOf(GAME))).willReturn(listOf(mine(TournamentBoardVotePick.BLACK)))

        val result = service.vote(VOTER, ID, GAME, TournamentBoardVotePick.WHITE)

        assertThat(result.mine).isEqualTo(TournamentBoardVotePick.BLACK)
        assertThat(result.white).isZero()

        // Nothing changed, so there is nothing new to tell the page.
        verify(events, never()).publishEvent(nn(any(StompSendEvent::class.java)))
    }

    @Test
    fun `neither player may vote on their own board`() {
        given(pairings.findByGameId(GAME)).willReturn(pairing())

        for (player in listOf(WHITE_PLAYER, BLACK_PLAYER)) {
            assertThatThrownBy { service.vote(player, ID, GAME, TournamentBoardVotePick.WHITE) }
                .isInstanceOfSatisfying(ApiException::class.java) {
                    assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
                }
        }

        verify(votes, never()).castVote(anyString(), anyString(), anyLong(), anyString())
    }

    @Test
    fun `a board that has finished takes no more votes`() {
        given(pairings.findByGameId(GAME)).willReturn(pairing(finishedAt = Instant.now()))

        assertThatThrownBy { service.vote(VOTER, ID, GAME, TournamentBoardVotePick.DRAW) }
            .isInstanceOfSatisfying(ApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT)
            }

        verify(events, never()).publishEvent(nn(any(StompSendEvent::class.java)))
    }

    @Test
    fun `a game that is not a board of this tournament is not found`() {
        given(pairings.findByGameId(GAME)).willReturn(pairing(tournamentId = "another000001"))
        given(pairings.findByGameId("nosuchgame")).willReturn(null)

        for (game in listOf(GAME, "nosuchgame")) {
            assertThatThrownBy { service.vote(VOTER, ID, game, TournamentBoardVotePick.DRAW) }
                .isInstanceOfSatisfying(ApiException::class.java) {
                    assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
                }
        }
    }

    @Test
    fun `the tallies cover every board in play, with the viewer's own pick when signed in`() {
        val other = "game00000002"

        given(pairings.findAllByTournamentIdAndFinishedAtIsNull(ID)).willReturn(listOf(pairing(), pairing(gameId = other)))
        given(votes.tally(listOf(GAME, other))).willReturn(listOf(row(TournamentBoardVotePick.DRAW, 2)))
        given(votes.findPicks(VOTER, listOf(GAME, other))).willReturn(listOf(mine(TournamentBoardVotePick.DRAW)))

        assertThat(service.tallies(ID, VOTER)).containsExactly(
            TournamentBoardVoteDto(GAME, white = 0, draw = 2, black = 0, mine = TournamentBoardVotePick.DRAW),
            TournamentBoardVoteDto(other, white = 0, draw = 0, black = 0, mine = null),
        )
    }

    @Test
    fun `a guest gets the same tallies with no pick of their own`() {
        given(pairings.findAllByTournamentIdAndFinishedAtIsNull(ID)).willReturn(listOf(pairing()))
        given(votes.tally(listOf(GAME))).willReturn(listOf(row(TournamentBoardVotePick.BLACK, 4)))

        assertThat(service.tallies(ID, null)).containsExactly(
            TournamentBoardVoteDto(GAME, white = 0, draw = 0, black = 4, mine = null),
        )

        verify(votes, never()).findPicks(anyLong(), nn(any()))
    }

    @Test
    fun `an arena with nothing in play has no tallies and asks the database nothing`() {
        given(pairings.findAllByTournamentIdAndFinishedAtIsNull(ID)).willReturn(emptyList())

        assertThat(service.tallies(ID, VOTER)).isEmpty()

        verify(votes, never()).tally(nn(any()))
    }

    private fun row(
        pick: TournamentBoardVotePick,
        count: Long,
        gameId: String = GAME,
    ) = TournamentBoardVoteCount(gameId, pick.name, count)

    private fun mine(
        pick: TournamentBoardVotePick,
        gameId: String = GAME,
    ) = TournamentBoardVoteOwnPick(gameId, pick.name)

    private fun pairing(
        gameId: String = GAME,
        tournamentId: String = ID,
        finishedAt: Instant? = null,
    ) = TournamentPairing(
        tournament = arena(tournamentId),
        gameId = gameId,
        sequence = 1,
        boardNumber = 1,
        whiteUserId = WHITE_PLAYER,
        blackUserId = BLACK_PLAYER,
        finishedAt = finishedAt,
    )

    private fun arena(id: String): Tournament {
        val now = Instant.now()

        return Tournament(
            id = id,
            name = "Hourly Blitz Arena",
            slug = "hba9xk2",
            status = TournamentStatus.RUNNING,
            organizer = User(id = 1, email = "o@example.com", nickname = "o", roles = listOf(UserRole.USER)),
            startsAt = now.minus(Duration.ofMinutes(10)),
            endsAt = now.plus(Duration.ofMinutes(35)),
            durationMins = 45,
            entryFee = BigDecimal.ZERO,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val ID = "tourney000001"
        const val GAME = "game00000001"
        const val VOTER = 7L
        const val WHITE_PLAYER = 11L
        const val BLACK_PLAYER = 12L
    }
}
