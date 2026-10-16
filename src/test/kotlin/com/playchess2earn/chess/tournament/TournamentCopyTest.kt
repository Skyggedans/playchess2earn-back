package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

/**
 * `copy()` has to carry every column (EG-602).
 *
 * The youth flag is fixed at create and never a transition's to change, so it
 * is not a parameter of `copy()` — and a copy that dropped it would quietly
 * turn a junior event into an ordinary one at its first transition, open to a
 * brand that is not carried for all ages.
 */
class TournamentCopyTest {
    private val startsAt = Instant.parse("2026-10-24T18:00:00Z")

    @Test
    fun `every transition keeps a youth event a youth event`() {
        val youth =
            Tournament(
                name = "Junior Arena",
                slug = "jr7k2p",
                organizer = User(id = 1L, email = "o@example.com", nickname = "organizer", roles = listOf(UserRole.USER)),
                startsAt = startsAt,
                endsAt = startsAt.plusSeconds(3600),
                durationMins = 60,
                youth = true,
            )

        val started = youth.copy(status = TournamentStatus.RUNNING, startedAt = startsAt)
        val finished = started.copy(status = TournamentStatus.COMPLETED, finishedAt = startsAt.plusSeconds(3600))
        val settled = finished.copy(settledAt = startsAt.plusSeconds(3700), pot = BigDecimal("100"))
        val watched = youth.copy(peakViewers = 12)

        listOf(started, finished, settled, watched).forEach {
            assertThat(it.youth).describedAs("youth after a copy to ${it.status}").isTrue()
        }
    }
}
