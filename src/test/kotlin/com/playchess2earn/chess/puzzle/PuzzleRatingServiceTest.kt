package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.rating.Glicko2
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Instant

class PuzzleRatingServiceTest {
    private val ratingRepository = mock(PuzzleRatingRepository::class.java)
    private val historyRepository = mock(PuzzleRatingHistoryRepository::class.java)
    private val attemptRepository = mock(PuzzleAttemptRepository::class.java)

    private val service = PuzzleRatingService(ratingRepository, historyRepository, attemptRepository)

    private val user =
        User(
            id = 1L,
            email = "p@example.com",
            nickname = "player",
            roles = listOf(UserRole.USER),
        )

    private val puzzle =
        Puzzle(
            id = 7L,
            lichessId = "seed0001",
            fen = "6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1",
            solutionUci = "a1a8",
            plyCount = 1,
            rating = 1600,
            ratingDev = 80,
            sortKey = 0.5,
        )

    @Test
    fun aCleanSolveAgainstAHarderPuzzleRaisesTheRating() {
        stubFirstAttempt()

        val after = service.applyAttempt(user, puzzle, attempt(PuzzleAttemptResult.SOLVED), "s1")

        assertThat(after).isNotNull()
        assertThat(after!!).isGreaterThan(Glicko2.DEFAULT_RATING)
    }

    @Test
    fun failingAnEasierPuzzleLowersTheRating() {
        stubFirstAttempt()
        given(ratingRepository.findByUserId(1L))
            .willReturn(PuzzleRating(id = 2L, user = user, rating = 1800.0, rd = 80.0))

        val after = service.applyAttempt(user, puzzle, attempt(PuzzleAttemptResult.FAILED), "s1")

        assertThat(after!!).isLessThan(1800.0)
    }

    @Test
    fun aHintedAttemptScoresNoRatingAtAll() {
        // This is what makes a free hint safe: it costs points, not money, and
        // buys no rating.
        stubFirstAttempt()

        val after =
            service.applyAttempt(
                user,
                puzzle,
                attempt(PuzzleAttemptResult.SOLVED, hintUsed = true),
                "s1",
            )

        assertThat(after).isNull()
        verify(ratingRepository, never()).save(nn(ArgumentMatchers.any(PuzzleRating::class.java)))
    }

    @Test
    fun aPuzzleTheUserHasSeenBeforeIsNeverRatedTwice() {
        // Otherwise a known position is a rating farm: solve it in one tab, then
        // answer instantly in another.
        given(attemptRepository.countByUserIdAndPuzzleId(1L, 7L)).willReturn(2L)

        assertThat(service.applyAttempt(user, puzzle, attempt(PuzzleAttemptResult.SOLVED), "s1")).isNull()
        verify(ratingRepository, never()).save(nn(ArgumentMatchers.any(PuzzleRating::class.java)))
    }

    @Test
    fun anUnfinishedAttemptIsNotRated() {
        stubFirstAttempt()

        assertThat(service.applyAttempt(user, puzzle, attempt(PuzzleAttemptResult.PENDING), "s1")).isNull()
        assertThat(service.applyAttempt(user, puzzle, attempt(PuzzleAttemptResult.TIMED_OUT), "s1")).isNull()
    }

    @Test
    fun ratingAnAttemptWritesAHistoryPointForTheGraph() {
        stubFirstAttempt()

        service.applyAttempt(user, puzzle, attempt(PuzzleAttemptResult.SOLVED), "s1")

        val captor = ArgumentCaptor.forClass(PuzzleRatingHistory::class.java)

        verify(historyRepository).save(nn(captor.capture()))
        assertThat(captor.value.sessionId).isEqualTo("s1")
        assertThat(captor.value.puzzleId).isEqualTo(7L)
    }

    @Test
    fun thePuzzlesOwnRatingIsNeverUpdatedInReturn() {
        // The bank ships static CC0 ratings; we consume them and do not run
        // Lichess's crowd-calibration system.
        stubFirstAttempt()

        service.applyAttempt(user, puzzle, attempt(PuzzleAttemptResult.SOLVED), "s1")

        val captor = ArgumentCaptor.forClass(PuzzleRating::class.java)

        verify(ratingRepository).save(nn(captor.capture()))
        assertThat(captor.value.user.id).isEqualTo(1L)
        assertThat(puzzle.rating).isEqualTo(1600)
    }

    @Test
    fun theRunningPeakOnlyEverClimbs() {
        stubFirstAttempt()
        given(ratingRepository.findByUserId(1L))
            .willReturn(PuzzleRating(id = 2L, user = user, rating = 1500.0, peak = 1900.0))

        service.applyAttempt(user, puzzle, attempt(PuzzleAttemptResult.FAILED), "s1")

        val captor = ArgumentCaptor.forClass(PuzzleRating::class.java)

        verify(ratingRepository).save(nn(captor.capture()))
        assertThat(captor.value.peak).isEqualTo(1900.0)
    }

    @Test
    fun aLayoffInflatesTheDeviationBeforeTheUpdate() {
        // Glicko-2's inactivity term: a rating nobody has tested for months is
        // less certain, so it should move further on the next result.
        stubFirstAttempt()
        given(ratingRepository.findByUserId(1L)).willReturn(
            PuzzleRating(
                id = 2L,
                user = user,
                rating = 1500.0,
                rd = 60.0,
                lastPlayedAt = Instant.now().minusSeconds(400L * 24 * 3600),
            ),
        )

        service.applyAttempt(user, puzzle, attempt(PuzzleAttemptResult.SOLVED), "s1")

        val captor = ArgumentCaptor.forClass(PuzzleRating::class.java)

        verify(ratingRepository).save(nn(captor.capture()))
        assertThat(captor.value.rd).isGreaterThan(60.0)
    }

    @Test
    fun aUserWithNoLadderYetStartsFromTheDefault() {
        given(ratingRepository.findByUserId(1L)).willReturn(null)

        assertThat(service.ratingOf(1L)).isEqualTo(Glicko2.DEFAULT_RATING.toInt())
    }

    @Test
    fun manyRatingsComeBackInOneQueryWithTheDefaultForAnyoneWithoutALadder() {
        // The hub's live strip asks for every opener at once; a user who has
        // never been rated gets the same default `ratingOf` would give.
        given(ratingRepository.findRatingsByUserIdIn(nn(ArgumentMatchers.any())))
            .willReturn(listOf(ratingRow(1L, 1712.4), ratingRow(3L, 1388.9)))

        assertThat(service.ratingsOf(listOf(1L, 2L, 3L)))
            .containsExactlyInAnyOrderEntriesOf(mapOf(1L to 1712, 2L to Glicko2.DEFAULT_RATING.toInt(), 3L to 1388))
        verify(ratingRepository).findRatingsByUserIdIn(nn(ArgumentMatchers.any()))
        verify(ratingRepository, never()).findByUserId(ArgumentMatchers.anyLong())
    }

    @Test
    fun askingForNobodyNeverTouchesTheDatabase() {
        assertThat(service.ratingsOf(emptyList())).isEmpty()
        verify(ratingRepository, never()).findRatingsByUserIdIn(nn(ArgumentMatchers.any()))
    }

    private fun ratingRow(
        userId: Long,
        rating: Double,
    ) = object : PuzzleUserRatingRow {
        override val userId = userId
        override val rating = rating
    }

    private fun attempt(
        result: PuzzleAttemptResult,
        hintUsed: Boolean = false,
    ) = PuzzleAttempt(
        id = 5L,
        player = mock(PuzzleSessionPlayer::class.java),
        puzzle = puzzle,
        user = user,
        ordinal = 0,
        result = result,
        hintUsed = hintUsed,
        servedAt = Instant.now(),
    )

    private fun stubFirstAttempt() {
        given(attemptRepository.countByUserIdAndPuzzleId(1L, 7L)).willReturn(1L)
        given(ratingRepository.save(nn(ArgumentMatchers.any(PuzzleRating::class.java))))
            .willAnswer { it.arguments[0] }
        given(historyRepository.save(nn(ArgumentMatchers.any(PuzzleRatingHistory::class.java))))
            .willAnswer { it.arguments[0] }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
