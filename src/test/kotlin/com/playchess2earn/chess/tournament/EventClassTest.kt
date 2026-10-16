package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The class a sponsor reads off a tournament (EG-602): youth first, then
 * rated, else casual.
 *
 * It is stored nowhere, so this derivation is the whole rule. The order is the
 * point: a rated event for juniors is still a youth event, and the brand and
 * mission limits that come with that must not be lost because the games
 * also count for rating.
 */
class EventClassTest {
    private val organizer = User(id = 1L, email = "o@example.com", nickname = "organizer", roles = listOf(UserRole.USER))

    private val startsAt = Instant.parse("2026-10-24T18:00:00Z")

    @Test
    fun `a youth event is YOUTH whether it is rated or not`() {
        assertThat(tournament(youth = true, rated = true).eventClass).isEqualTo(EventClass.YOUTH)
        assertThat(tournament(youth = true, rated = false).eventClass).isEqualTo(EventClass.YOUTH)
    }

    @Test
    fun `a rated event that is not for juniors is RATED`() {
        assertThat(tournament(youth = false, rated = true).eventClass).isEqualTo(EventClass.RATED)
    }

    @Test
    fun `an unrated event that is not for juniors is CASUAL`() {
        assertThat(tournament(youth = false, rated = false).eventClass).isEqualTo(EventClass.CASUAL)
    }

    @Test
    fun `a tournament made without the flag is an ordinary rated event`() {
        // The entity's own defaults, which every row from before V141 and every
        // caller that never heard of the flag relies on.
        val plain =
            Tournament(
                name = "Friday Night Blitz",
                slug = "fnb9xk2",
                organizer = organizer,
                startsAt = startsAt,
                endsAt = startsAt.plusSeconds(3600),
                durationMins = 60,
            )

        assertThat(plain.youth).isFalse()
        assertThat(plain.eventClass).isEqualTo(EventClass.RATED)
    }

    private fun tournament(
        youth: Boolean,
        rated: Boolean,
    ) = Tournament(
        name = "Junior Arena",
        slug = "jr7k2p",
        organizer = organizer,
        startsAt = startsAt,
        endsAt = startsAt.plusSeconds(3600),
        durationMins = 60,
        rated = rated,
        youth = youth,
    )
}
