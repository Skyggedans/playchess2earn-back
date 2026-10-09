package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.event.PuzzleSolvedEvent
import com.playchess2earn.chess.shared.event.ReferralActivatedEvent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * The campaign-wide signals, and the two readings each event supports.
 */
class MissionPlayerListenerTest {
    private val service = mock(MissionService::class.java)
    private val clock = Clock.fixed(Instant.parse("2026-10-09T00:04:00Z"), ZoneOffset.UTC)
    private val listener = MissionPlayerListener(service, clock)

    @Test
    fun `the day's first solve counts for both the daily and the streak`() {
        listener.onPuzzleSolved(PuzzleSolvedEvent(userId = 7, dayStreak = 3, isFirstToday = true))

        val signals = recorded()

        assertThat(signals.map { it.kind }).containsExactlyInAnyOrder(
            MissionSignalKind.PUZZLE_SOLVED,
            MissionSignalKind.PUZZLE_STREAK,
        )

        assertThat(signals.single { it.kind == MissionSignalKind.PUZZLE_STREAK }.value).isEqualTo(3)
    }

    @Test
    fun `the fifth solve of the day advances the streak and nothing else`() {
        // A once-a-day mission must not be paid five times for one afternoon of
        // grinding. The streak still gets the signal, and being a maximum it
        // changes nothing.
        listener.onPuzzleSolved(PuzzleSolvedEvent(userId = 7, dayStreak = 3, isFirstToday = false))

        assertThat(recorded().map { it.kind }).containsExactly(MissionSignalKind.PUZZLE_STREAK)
    }

    @Test
    fun `a puzzle signal names no tournament, because it belongs to none`() {
        listener.onPuzzleSolved(PuzzleSolvedEvent(userId = 7, dayStreak = 1, isFirstToday = true))

        assertThat(recorded()).allSatisfy({ assertThat(it.tournamentId).isNull() })
    }

    @Test
    fun `a referral pays the referrer, not the friend`() {
        listener.onReferralActivated(ReferralActivatedEvent(referrerUserId = 7, inviteeUserId = 9))

        val signal = recorded().single()

        assertThat(signal.kind).isEqualTo(MissionSignalKind.REFERRAL_ACTIVATED)
        assertThat(signal.userId).isEqualTo(7)
    }

    @Test
    fun `both puzzle signals say when it was solved, not when the event arrived`() {
        val solvedAt = Instant.parse("2026-10-08T23:59:30Z")

        listener.onPuzzleSolved(
            PuzzleSolvedEvent(userId = 7, dayStreak = 3, isFirstToday = true, occurredAt = solvedAt.toEpochMilli()),
        )

        assertThat(recorded().map { it.occurredAt }).containsExactly(solvedAt, solvedAt)
    }

    @Test
    fun `a referral signal says when the friend activated, not when the event arrived`() {
        val activatedAt = Instant.parse("2026-10-08T23:59:30Z")

        listener.onReferralActivated(
            ReferralActivatedEvent(referrerUserId = 7, inviteeUserId = 9, occurredAt = activatedAt.toEpochMilli()),
        )

        assertThat(recorded().single().occurredAt).isEqualTo(activatedAt)
    }

    @Test
    fun `neither handler carries a second Transactional`() {
        // A second one stops the application context from starting, and only
        // ModuleListenerAnnotationTest would catch it — after this class.
        MissionPlayerListener::class.java.declaredMethods
            .filter { it.name.startsWith("on") }
            .forEach { method ->
                assertThat(method.annotations.map { it.annotationClass.simpleName })
                    .contains("ApplicationModuleListener")
                    .doesNotContain("Transactional")
            }
    }

    private fun recorded(): List<MissionSignal> =
        mockingDetails(service)
            .invocations
            .filter { it.method.name == "record" }
            .map { it.arguments[0] as MissionSignal }
}
