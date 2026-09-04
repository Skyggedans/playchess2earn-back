package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.time.Instant
import java.util.Optional

/**
 * Telling a player their standing moved.
 *
 * `Kind.RANK` was declared on the wire from the beginning and never sent once,
 * so the viewer's own row stood still until they reloaded the page. What the
 * frame carries matters as much as that it is sent: the client draws these
 * numbers beside the rank, and the award for one game is not a score.
 */
class TournamentRankBroadcastTest {
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val pairingRepository = mock(TournamentPairingRepository::class.java)
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val guard = mock(TournamentGuard::class.java)
    private val broadcaster = mock(TournamentBroadcaster::class.java)
    private val queryService = mock(TournamentQueryService::class.java)

    private val service =
        TournamentResultService(
            playerRepository,
            pairingRepository,
            tournamentRepository,
            guard,
            broadcaster,
            queryService,
        )

    @Test
    fun `both sides are told where they now stand`() {
        record(winnerUserId = WHITE_ID, isVoid = false)

        verify(broadcaster, times(2)).publishRank(anyLong(), anyString(), anyInt(), anyInt(), anyBoolean())
    }

    @Test
    fun `the frame carries the player's total, not the award for one game`() {
        // The award is 2 for a win, and the winner arrived on 10. Sending the
        // award would read on the client as a scoreboard that had lost its
        // history — the number sits next to the rank.
        record(winnerUserId = WHITE_ID, isVoid = false)

        verify(broadcaster).publishRank(
            userId = WHITE_ID,
            tournamentId = TOURNAMENT_ID,
            rank = 1,
            points = 12,
            isOnFire = false,
        )
    }

    @Test
    fun `a void moved nothing, so nothing is announced`() {
        record(winnerUserId = null, isVoid = true)

        verify(broadcaster, never()).publishRank(anyLong(), anyString(), anyInt(), anyInt(), anyBoolean())
    }

    private fun record(
        winnerUserId: Long?,
        isVoid: Boolean,
    ) {
        val white = player(WHITE_ID, points = 10)
        val black = player(BLACK_ID, points = 6)

        given(pairingRepository.findByGameId(GAME_ID)).willReturn(pairing())
        given(playerRepository.findByTournamentIdAndUserId(TOURNAMENT_ID, WHITE_ID)).willReturn(white)
        given(playerRepository.findByTournamentIdAndUserId(TOURNAMENT_ID, BLACK_ID)).willReturn(black)
        given(playerRepository.save(nn(any(TournamentPlayer::class.java)))).willAnswer { it.arguments[0] }
        given(pairingRepository.save(nn(any(TournamentPairing::class.java)))).willAnswer { it.arguments[0] }
        given(tournamentRepository.findById(TOURNAMENT_ID)).willReturn(Optional.empty())
        given(
            playerRepository.rankOf(
                nn(anyString()),
                anyInt(),
                anyLong(),
                anyInt(),
                anyLong(),
            ),
        ).willReturn(1L)

        service.record(GAME_ID, winnerUserId, isVoid)
    }

    private fun pairing() =
        TournamentPairing(
            id = 1L,
            tournament = tournament(),
            gameId = GAME_ID,
            sequence = 1,
            boardNumber = 1,
            whiteUserId = WHITE_ID,
            blackUserId = BLACK_ID,
            startedAt = Instant.parse("2026-08-03T18:00:00Z"),
        )

    private fun player(
        userId: Long,
        points: Int,
    ) = TournamentPlayer(
        id = userId,
        tournament = tournament(),
        user = user(userId),
        points = points,
    )

    private fun tournament(): Tournament {
        val now = Instant.parse("2026-08-03T18:00:00Z")

        return Tournament(
            id = TOURNAMENT_ID,
            name = "Friday Night Blitz",
            slug = "fnb9xk2",
            organizer = user(900L),
            status = TournamentStatus.RUNNING,
            startsAt = now,
            endsAt = now.plusSeconds(3600),
            durationMins = 60,
        )
    }

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun <T> any(type: Class<T>): T = nn(org.mockito.ArgumentMatchers.any(type))

    private companion object {
        const val TOURNAMENT_ID = "tourney000001"
        const val GAME_ID = "game000000001"
        const val WHITE_ID = 1L
        const val BLACK_ID = 2L
    }
}
