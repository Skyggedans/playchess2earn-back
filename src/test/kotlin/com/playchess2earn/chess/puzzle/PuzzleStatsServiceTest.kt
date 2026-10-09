package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.event.PuzzleSolvedEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class PuzzleStatsServiceTest {
    private val statsRepository = mock(PuzzleStatsRepository::class.java)

    private val today = LocalDate.of(2026, 8, 1)
    private val clock = Clock.fixed(today.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC)

    private val eventPublisher = mock(org.springframework.context.ApplicationEventPublisher::class.java)

    private val service = PuzzleStatsService(statsRepository, clock, eventPublisher)

    private val user =
        User(
            id = 1L,
            email = "p@example.com",
            nickname = "player",
            roles = listOf(UserRole.USER),
        )

    @Test
    fun aSolveYesterdayExtendsTheStreak() {
        stub(PuzzleStats(user = user, dayStreak = 4, bestStreak = 9, lastSolvedOn = today.minusDays(1)))

        service.recordAttempt(user, isSolved = true)

        assertThat(saved().dayStreak).isEqualTo(5)
    }

    @Test
    fun aSecondSolveOnTheSameDayDoesNotAdvanceTheStreak() {
        // It is a *day* streak: grinding twenty puzzles today is still one day.
        stub(PuzzleStats(user = user, dayStreak = 4, lastSolvedOn = today))

        service.recordAttempt(user, isSolved = true)

        assertThat(saved().dayStreak).isEqualTo(4)
    }

    @Test
    fun aGapOfAClearDayBreaksTheStreak() {
        stub(PuzzleStats(user = user, dayStreak = 12, bestStreak = 12, lastSolvedOn = today.minusDays(2)))

        service.recordAttempt(user, isSolved = true)

        assertThat(saved().dayStreak).isEqualTo(1)
    }

    @Test
    fun aBrokenStreakStillLeavesTheBestOneStanding() {
        stub(PuzzleStats(user = user, dayStreak = 12, bestStreak = 12, lastSolvedOn = today.minusDays(5)))

        service.recordAttempt(user, isSolved = true)

        assertThat(saved().bestStreak).isEqualTo(12)
    }

    @Test
    fun theFirstEverSolveStartsTheStreakAtOne() {
        stub(null)

        service.recordAttempt(user, isSolved = true)

        val row = saved()

        assertThat(row.dayStreak).isEqualTo(1)
        assertThat(row.bestStreak).isEqualTo(1)
        assertThat(row.solvedCount).isEqualTo(1)
    }

    @Test
    fun theSolveIsPublishedWithTheMomentItHappened() {
        // A per-day mission keys its period by this, not by when the event is
        // delivered, which can be after midnight (EG-545).
        stub(PuzzleStats(user = user, dayStreak = 4, lastSolvedOn = today.minusDays(1)))

        service.recordAttempt(user, isSolved = true)

        val event = ArgumentCaptor.forClass(PuzzleSolvedEvent::class.java)

        verify(eventPublisher).publishEvent(nn(event.capture()))

        assertThat(event.value.occurredAt).isEqualTo(instant().toEpochMilli())
    }

    @Test
    fun aFailedAttemptCountsButLeavesTheStreakAlone() {
        // A miss should not punish a run that is still alive for the day.
        stub(PuzzleStats(user = user, dayStreak = 7, lastSolvedOn = today.minusDays(1)))

        service.recordAttempt(user, isSolved = false)

        val row = saved()

        assertThat(row.failedCount).isEqualTo(1)
        assertThat(row.dayStreak).isEqualTo(7)
    }

    @Test
    fun theFreeDailyPuzzleIsAvailableUntilItIsTakenToday() {
        given(statsRepository.findByUserId(1L))
            .willReturn(PuzzleStats(user = user, lastFreeOn = today.minusDays(1)))

        assertThat(service.isFreeAvailable(1L)).isTrue()

        given(statsRepository.findByUserId(1L))
            .willReturn(PuzzleStats(user = user, lastFreeOn = today))

        assertThat(service.isFreeAvailable(1L)).isFalse()
    }

    @Test
    fun aUserWhoHasNeverPlayedHasTheirFreePuzzleAvailable() {
        given(statsRepository.findByUserId(1L)).willReturn(null)

        assertThat(service.isFreeAvailable(1L)).isTrue()
    }

    @Test
    fun aSettledPaidSessionMovesTheMoneyTotals() {
        stub(PuzzleStats(user = user, netEarned = BigDecimal("40.00")))

        service.recordPaidSession(user, net = BigDecimal("9.00"), isWon = true)

        val row = saved()

        assertThat(row.netEarned).isEqualByComparingTo("49.00")
        assertThat(row.paidSessions).isEqualTo(1)
        assertThat(row.paidSessionsWon).isEqualTo(1)
    }

    @Test
    fun aLostPaidSessionSubtractsAndDoesNotCountAsAWin() {
        stub(PuzzleStats(user = user, netEarned = BigDecimal("40.00")))

        service.recordPaidSession(user, net = BigDecimal("-10.00"), isWon = false)

        val row = saved()

        assertThat(row.netEarned).isEqualByComparingTo("30.00")
        assertThat(row.paidSessionsWon).isZero()
    }

    @Test
    fun theWinRateIsAWholePercentageAndZeroBeforeAnyPaidSession() {
        assertThat(PuzzleStats(user = user).winRatePercent).isZero()
        assertThat(PuzzleStats(user = user, paidSessions = 8, paidSessionsWon = 5).winRatePercent)
            .isEqualTo(62)
    }

    private fun stub(existing: PuzzleStats?) {
        given(statsRepository.findByUserId(1L)).willReturn(existing)
        given(statsRepository.save(nn(org.mockito.ArgumentMatchers.any(PuzzleStats::class.java))))
            .willAnswer { it.arguments[0] }
    }

    private fun saved(): PuzzleStats {
        val captor = ArgumentCaptor.forClass(PuzzleStats::class.java)

        verify(statsRepository).save(nn(captor.capture()))

        return captor.value
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun instant(): Instant = clock.instant()
}
