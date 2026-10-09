package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.event.TournamentCompletedEvent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * The seam between "this arena is over" and a player's card.
 *
 * The listener itself is four lines; what is worth pinning is what it refuses
 * to know. The event carries who finished and how many games they played, and
 * a mission that rewarded winning could not be written here even if a template
 * for it existed — there is nothing in hand to write it from.
 */
class MissionTournamentListenerTest {
    private val service = mock(MissionService::class.java)
    private val clock = Clock.fixed(Instant.parse("2026-10-09T00:04:00Z"), ZoneOffset.UTC)
    private val listener = MissionTournamentListener(service, clock)

    @Test
    fun `every finisher gets their own signal, carrying their own count`() {
        listener.onTournamentCompleted(
            TournamentCompletedEvent(tournamentId = "t1", finishers = mapOf(7L to 4, 9L to 2)),
        )

        val signals = recorded()

        assertThat(signals).hasSize(2)
        assertThat(signals.map { it.userId }).containsExactlyInAnyOrder(7L, 9L)
        assertThat(signals.single { it.userId == 7L }.value).isEqualTo(4)
        assertThat(signals).allSatisfy({
            assertThat(it.kind).isEqualTo(MissionSignalKind.TOURNAMENT_FINISHED)
            assertThat(it.tournamentId).isEqualTo("t1")
        })
    }

    @Test
    fun `an event with nobody left standing signals nothing`() {
        listener.onTournamentCompleted(
            TournamentCompletedEvent(tournamentId = "t1", finishers = emptyMap()),
        )

        assertThat(recorded()).isEmpty()
    }

    @Test
    fun `every finisher's signal says when the event completed, not when it arrived`() {
        val completedAt = Instant.parse("2026-10-08T23:59:30Z")

        listener.onTournamentCompleted(
            TournamentCompletedEvent(
                tournamentId = "t1",
                finishers = mapOf(7L to 4, 9L to 2),
                occurredAt = completedAt.toEpochMilli(),
            ),
        )

        assertThat(recorded().map { it.occurredAt }).containsExactly(completedAt, completedAt)
    }

    @Test
    fun `it carries no second Transactional, which would stop the app booting`() {
        // ModuleListenerAnnotationTest enforces this across the codebase; the
        // note is here because this listener is the one somebody will copy.
        val method = MissionTournamentListener::class.java
            .getDeclaredMethod("onTournamentCompleted", TournamentCompletedEvent::class.java)

        assertThat(method.annotations.map { it.annotationClass.simpleName })
            .contains("ApplicationModuleListener")
            .doesNotContain("Transactional")
    }

    private fun recorded(): List<MissionSignal> =
        mockingDetails(service)
            .invocations
            .filter { it.method.name == "record" }
            .map { it.arguments[0] as MissionSignal }
}
