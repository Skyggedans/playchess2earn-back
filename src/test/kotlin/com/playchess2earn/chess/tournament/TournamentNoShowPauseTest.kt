package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.time.Instant
import java.util.Optional

/**
 * What the arena does with a player who did not come to the board (EG-727).
 *
 * A pairing lost for want of a first move is scored like any other loss
 * (GR-ROUND-10). The arena then paired the absent player again within the
 * second, and again: in a ten-minute arena of two, 17 of 18 games were such
 * forfeits. A no-show now takes the player out of the pairing pool until they
 * say they are back; their points stay on the board.
 */
class TournamentNoShowPauseTest {
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val pairingRepository = mock(TournamentPairingRepository::class.java)
    private val tournamentRepository = mock(TournamentRepository::class.java)

    private val service =
        TournamentResultService(
            playerRepository,
            pairingRepository,
            tournamentRepository,
            mock(TournamentGuard::class.java),
            mock(TournamentBroadcaster::class.java),
            mock(TournamentQueryService::class.java),
        )

    @Test
    @GameRule("GR-ROUND-12")
    fun `a player who made no first move is paused, and keeps the points they had`() {
        record(winnerUserId = BLACK_ID, absentUserId = WHITE_ID)

        val white = lastSaved(WHITE_ID)

        assertThat(white.status).isEqualTo(TournamentPlayerStatus.PAUSED)
        assertThat(white.points).isEqualTo(10)
        assertThat(lastSaved(BLACK_ID).status).isEqualTo(TournamentPlayerStatus.REGISTERED)
    }

    @Test
    fun `a pairing lost over the board pauses nobody`() {
        record(winnerUserId = BLACK_ID, absentUserId = null)

        assertThat(lastSaved(WHITE_ID).status).isEqualTo(TournamentPlayerStatus.REGISTERED)
        assertThat(lastSaved(BLACK_ID).status).isEqualTo(TournamentPlayerStatus.REGISTERED)
    }

    private fun lastSaved(userId: Long): TournamentPlayer {
        val saved = ArgumentCaptor.forClass(TournamentPlayer::class.java)
        verify(playerRepository, atLeastOnce()).save(nn(saved.capture()))

        return saved.allValues.last { it.user.id == userId }
    }

    private fun record(
        winnerUserId: Long?,
        absentUserId: Long?,
    ) {
        given(pairingRepository.findByGameId(GAME_ID)).willReturn(pairing())
        given(playerRepository.findByTournamentIdAndUserId(TOURNAMENT_ID, WHITE_ID)).willReturn(player(WHITE_ID, points = 10))
        given(playerRepository.findByTournamentIdAndUserId(TOURNAMENT_ID, BLACK_ID)).willReturn(player(BLACK_ID, points = 6))
        given(playerRepository.save(nn(any(TournamentPlayer::class.java)))).willAnswer { it.arguments[0] }
        given(pairingRepository.save(nn(any(TournamentPairing::class.java)))).willAnswer { it.arguments[0] }
        given(tournamentRepository.findById(TOURNAMENT_ID)).willReturn(Optional.empty())
        given(playerRepository.rankOf(nn(anyString()), anyInt(), anyLong(), anyInt(), anyLong())).willReturn(1L)

        service.record(GAME_ID, winnerUserId, isVoid = false, absentUserId = absentUserId)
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
        user = User(id = userId, email = "u$userId@example.com", nickname = "u$userId", roles = listOf(UserRole.USER)),
        points = points,
    )

    private fun tournament(): Tournament {
        val now = Instant.parse("2026-08-03T18:00:00Z")

        return Tournament(
            id = TOURNAMENT_ID,
            name = "Friday Night Blitz",
            slug = "fnb9xk2",
            organizer = User(id = 900L, email = "o@example.com", nickname = "organizer", roles = listOf(UserRole.USER)),
            status = TournamentStatus.RUNNING,
            startsAt = now,
            endsAt = now.plusSeconds(3600),
            durationMins = 60,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun <T> any(type: Class<T>): T = nn(org.mockito.ArgumentMatchers.any(type))

    private companion object {
        const val GAME_ID = "g1"
        const val TOURNAMENT_ID = "tourney000001"
        const val WHITE_ID = 1L
        const val BLACK_ID = 2L
    }
}
