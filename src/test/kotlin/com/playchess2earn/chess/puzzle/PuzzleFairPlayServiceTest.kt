package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.fairplay.FairPlayPuzzleReportService
import com.playchess2earn.chess.fairplay.PuzzleFairPlayEvidence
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
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.data.domain.Pageable
import java.math.BigDecimal
import java.time.Instant

/**
 * Paid puzzle results feeding the fair-play pipeline (EG-818): a settled
 * session is scored per player over their rolling window of paid attempts,
 * and a score over the threshold is a fairplay report and a withdrawal hold —
 * evidence for a person, never an automatic sanction.
 */
class PuzzleFairPlayServiceTest {
    private val attemptRepository = mock(PuzzleAttemptRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val ratingService = mock(PuzzleRatingService::class.java)
    private val reports = mock(FairPlayPuzzleReportService::class.java)
    private val properties = PuzzleProperties()

    private val service =
        PuzzleFairPlayService(
            attemptRepository = attemptRepository,
            playerRepository = playerRepository,
            ratingService = ratingService,
            scorer = PuzzleRiskScorer(properties),
            reports = reports,
            properties = properties,
        )

    private val user = User(id = 1L, email = "a@example.com", nickname = "ann", roles = listOf(UserRole.USER))

    private val session =
        PuzzleSession(
            id = "s1",
            mode = PuzzleMode.RUSH,
            status = PuzzleSessionStatus.FINISHED,
            stake = BigDecimal("10"),
        )

    private val player = PuzzleSessionPlayer(id = 3L, session = session, user = user, seat = 0)

    private fun puzzle(rating: Int) =
        Puzzle(
            id = rating.toLong(),
            lichessId = "p$rating",
            fen = "6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1",
            solutionUci = "a1a8 g8h8 a8b8",
            plyCount = 3,
            rating = rating,
            ratingDev = 80,
            sortKey = 0.2,
        )

    private fun attempt(
        rating: Int,
        solved: Boolean,
        elapsedMs: Long,
    ) = PuzzleAttempt(
        player = player,
        puzzle = puzzle(rating),
        user = user,
        ordinal = 0,
        result = if (solved) PuzzleAttemptResult.SOLVED else PuzzleAttemptResult.FAILED,
        servedAt = Instant.now().minusSeconds(60),
        settledAt = Instant.now(),
        elapsedMs = elapsedMs,
    )

    private fun window(attempts: List<PuzzleAttempt>) {
        given(
            attemptRepository.findRecentPaidSettled(
                ArgumentMatchers.eq(1L) ?: 1L,
                ArgumentMatchers.any(Instant::class.java) ?: Instant.now(),
                ArgumentMatchers.anyCollection<PuzzleAttemptResult>() ?: emptyList(),
                ArgumentMatchers.any(Pageable::class.java) ?: Pageable.unpaged(),
            ),
        ).willReturn(attempts)
        given(ratingService.ratingOf(1L)).willReturn(1500)
        given(playerRepository.save(ArgumentMatchers.any(PuzzleSessionPlayer::class.java) ?: player)).willAnswer { it.arguments[0] }
    }

    @Test
    fun `an engine-like window is reported and held, with its score kept on the seat`() {
        window((0 until 30).map { attempt(rating = 2200 + (it % 5) * 50, solved = true, elapsedMs = 2_300) })

        val scores = service.assess(session, listOf(player))

        val evidence = ArgumentCaptor.forClass(PuzzleFairPlayEvidence::class.java)

        verify(reports).record(evidence.capture() ?: sample())
        assertThat(evidence.value.sessionId).isEqualTo("s1")
        assertThat(evidence.value.userId).isEqualTo(1L)
        assertThat(evidence.value.nickname).isEqualTo("ann")
        assertThat(evidence.value.risk).isGreaterThanOrEqualTo(properties.fairPlay.reportRisk.toDouble())
        assertThat(evidence.value.reasons).contains(PuzzleRiskReason.SOLVE_RATE_ABOVE_RATING.name)
        assertThat(evidence.value.heldUntil).isAfter(java.util.Date())

        val saved = ArgumentCaptor.forClass(PuzzleSessionPlayer::class.java)

        verify(playerRepository).save(saved.capture() ?: player)
        assertThat(saved.value.riskScore).isEqualTo(scores[3L]?.score)
        assertThat(saved.value.riskReasons).contains(PuzzleRiskReason.SOLVE_RATE_ABOVE_RATING.name)
    }

    @Test
    fun `a human-like window writes no report, only the score on the seat`() {
        window(
            (0 until 30).map {
                val rating = 1300 + (it % 9) * 50

                attempt(rating = rating, solved = it % 2 == 0, elapsedMs = 2 * (6_000L + (rating - 1300) * 60L))
            },
        )

        val scores = service.assess(session, listOf(player))

        verify(reports, never()).record(ArgumentMatchers.any(PuzzleFairPlayEvidence::class.java) ?: sample())
        assertThat(scores[3L]?.score).isLessThan(properties.fairPlay.reportRisk)
    }

    @Test
    fun `the free daily puzzle is never scored`() {
        val free = PuzzleSession(id = "f1", mode = PuzzleMode.FREE, status = PuzzleSessionStatus.FINISHED)

        assertThat(service.assess(free, listOf(player))).isEmpty()

        verifyNoInteractions(attemptRepository, reports)
    }

    @Test
    fun `scoring is off when its switch is`() {
        val off =
            PuzzleFairPlayService(
                attemptRepository = attemptRepository,
                playerRepository = playerRepository,
                ratingService = ratingService,
                scorer = PuzzleRiskScorer(properties),
                reports = reports,
                properties = properties.copy(fairPlay = properties.fairPlay.copy(enabled = false)),
            )

        assertThat(off.assess(session, listOf(player))).isEmpty()

        verifyNoInteractions(attemptRepository, reports)
    }

    private fun sample() =
        PuzzleFairPlayEvidence(
            sessionId = "",
            seat = 0,
            userId = 0,
            nickname = "",
            stake = null,
            risk = 0.0,
            reasons = emptyList(),
            heldUntil = null,
            detailsJson = null,
        )
}
