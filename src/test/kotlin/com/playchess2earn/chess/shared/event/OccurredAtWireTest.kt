package com.playchess2earn.chess.shared.event

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * `occurredAt` on the events a mission's period is keyed by (EG-545), as
 * `event_publication` stores them.
 *
 * Two ways this breaks without a failing service test. A publication stored
 * before the field existed has to keep reading, or EG-510 resubmits it until it
 * is dead. And the field has to stay a number: the primary mapper has no
 * JSR-310 module, so an `Instant` here would fail the publication at the
 * commit that stores it.
 */
class OccurredAtWireTest {
    private val serializer = modulithEventSerializer()

    @ParameterizedTest(name = "{0}")
    @MethodSource("storedBeforeOccurredAt")
    fun `a publication stored before occurredAt existed still reads, with none`(
        type: Class<*>,
        stored: String,
    ) {
        val event = serializer.deserialize(stored, type)

        assertThat(event).hasFieldOrPropertyWithValue("occurredAt", null)
    }

    @Test
    fun `occurredAt is written as a bare integer and read back as the same one`() {
        val event = PuzzleSolvedEvent(userId = 2, dayStreak = 1, isFirstToday = true, occurredAt = SOLVED_AT)

        val stored = serializer.serialize(event).toString()

        assertThat(stored).contains("\"occurredAt\":$SOLVED_AT")
        assertThat(serializer.deserialize(stored, PuzzleSolvedEvent::class.java)).isEqualTo(event)
    }

    @Test
    fun `the referral and tournament events keep their occurredAt through the store`() {
        val referral = ReferralActivatedEvent(referrerUserId = 2, inviteeUserId = 9, occurredAt = SOLVED_AT)
        val tournament =
            TournamentCompletedEvent(
                tournamentId = "tourney000001",
                finishers = mapOf(2L to 4),
                occurredAt = SOLVED_AT,
            )

        assertThat(roundTrip(referral)).isEqualTo(referral)
        assertThat(roundTrip(tournament)).isEqualTo(tournament)
    }

    private fun roundTrip(event: Any): Any = serializer.deserialize(serializer.serialize(event), event.javaClass)

    companion object {
        /** 2026-10-08T23:59:30Z. */
        private const val SOLVED_AT = 1_791_503_970_000L

        /** The shapes Modulith wrote for these three before EG-545. */
        @JvmStatic
        fun storedBeforeOccurredAt(): List<Arguments> =
            listOf(
                Arguments.of(PuzzleSolvedEvent::class.java, """{"userId":2,"dayStreak":3,"isFirstToday":true}"""),
                Arguments.of(ReferralActivatedEvent::class.java, """{"referrerUserId":2,"inviteeUserId":9}"""),
                Arguments.of(
                    TournamentCompletedEvent::class.java,
                    """{"tournamentId":"tourney000001","finishers":{"2":4}}""",
                ),
            )
    }
}
