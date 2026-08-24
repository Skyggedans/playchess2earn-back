package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.tribunal.dto.CalibrationAnswerRequest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.Optional

/**
 * What a calibration paper may be drawn from, and how a sitting is scored.
 *
 * The draw rules are the whole fairness argument: a candidate marked wrong on a
 * case the panel itself split over, or on one an appeal later overturned, has
 * been failed by the test rather than by their judgement.
 */
class CalibrationServiceTest {
    private val sessionRepository = mock(CalibrationSessionRepository::class.java)
    private val answerRepository = mock(CalibrationAnswerRepository::class.java)
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val voteRepository = mock(TribunalVoteRepository::class.java)
    private val props = TribunalModeratorProperties(calibrationQuestions = 2, calibrationPassMark = 2)

    private val service =
        CalibrationService(sessionRepository, answerRepository, caseRepository, voteRepository, props)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /**
     * Mimics the conditional `close` + re-read the service does: the update
     * only lands while the session is still open, and the caller then reads
     * whatever is actually stored.
     */
    private fun stubClose(session: CalibrationSession) {
        val stored = arrayOf(session)

        given(sessionRepository.findById(session.id!!)).willAnswer { Optional.of(stored[0]) }
        given(
            sessionRepository.close(anyLong(), nn(any(Date::class.java)), anyInt(), anyBoolean()),
        ).willAnswer { invocation ->
            if (stored[0].submittedAt != null) {
                0
            } else {
                stored[0] =
                    stored[0].copy(
                        submittedAt = invocation.getArgument(1),
                        score = invocation.getArgument(2),
                        passed = invocation.getArgument(3),
                    )

                1
            }
        }
    }

    private fun case(
        id: Long,
        verdict: Verdict = Verdict.GUILTY,
        accused: String = "someone",
        reporter: String? = null,
    ) = TribunalCase(
        id = id,
        type = TribunalCaseType.ENGINE_ASSISTANCE,
        accusedNickname = accused,
        reporterNickname = reporter,
        status = CaseStatus.RESOLVED,
        verdict = verdict,
        evidence = "evidence",
        resolvedAt = Date.from(Instant.now().minusSeconds(id)),
    )

    private fun vote(caseId: Long, choice: VoteChoice?, reviewer: String = "someone_else") =
        TribunalVote(
            id = caseId * 100,
            caseId = caseId,
            reviewerNickname = reviewer,
            vote = choice,
            sealedAt = Date(),
        )

    private fun stubDraw(cases: List<TribunalCase>, votes: List<TribunalVote>) {
        given(caseRepository.findCalibrationCandidates("cand")).willReturn(cases)
        given(voteRepository.findAllByCaseIdIn(nn(any()))).willReturn(votes)
        given(sessionRepository.findFirstByUserIdOrderByStartedAtDesc(1L)).willReturn(null)
        given(sessionRepository.existsByUserIdAndPassedTrue(1L)).willReturn(false)
        given(sessionRepository.save(nn(any(CalibrationSession::class.java)))).willAnswer { invocation ->
            val session = invocation.getArgument<CalibrationSession>(0)

            CalibrationSession(
                id = 7L,
                userId = session.userId,
                attempt = session.attempt,
                startedAt = session.startedAt,
                expiresAt = session.expiresAt,
                submittedAt = session.submittedAt,
                score = session.score,
                questionsAsked = session.questionsAsked,
                passMark = session.passMark,
                passed = session.passed,
            )
        }
        // The paper is written and then read back to build the DTO, so the fake
        // has to remember it — a repository that forgets makes every question
        // vanish and the assertions below meaningless.
        val written = mutableListOf<CalibrationAnswer>()

        given(answerRepository.saveAll(nn(any<List<CalibrationAnswer>>()))).willAnswer { invocation ->
            written.clear()
            written += invocation.getArgument<List<CalibrationAnswer>>(0)

            written
        }
        given(answerRepository.findAllBySessionIdOrderByPositionAsc(7L)).willAnswer { written.toList() }
        given(caseRepository.findAllById(nn(any()))).willReturn(cases)
    }

    @Test
    fun `a unanimous panel is what makes a case askable`() {
        stubDraw(
            listOf(case(1), case(2)),
            listOf(
                vote(1, VoteChoice.GUILTY),
                vote(1, VoteChoice.GUILTY, "b"),
                vote(2, VoteChoice.GUILTY),
                vote(2, VoteChoice.GUILTY, "b"),
            ),
        )

        val session = service.start(1L, "cand")

        assertThat(session.questions).hasSize(2)
        // The public face of the case and nothing else: no verdict field exists
        // on the question DTO at all.
        assertThat(session.questions.first().evidence).isEqualTo("evidence")
    }

    @Test
    fun `a case the panel split over is never asked`() {
        stubDraw(
            listOf(case(1), case(2), case(3)),
            listOf(
                vote(1, VoteChoice.GUILTY),
                // One dissent is enough: a case reasonable people disagreed
                // about cannot mark anybody wrong.
                vote(1, VoteChoice.NOT_GUILTY, "b"),
                vote(2, VoteChoice.GUILTY),
                vote(3, VoteChoice.GUILTY),
            ),
        )

        val session = service.start(1L, "cand")

        assertThat(session.questions.map { it.caseId }).containsExactlyInAnyOrder(2L, 3L)
    }

    @Test
    fun `a case the candidate themselves reviewed is never asked`() {
        stubDraw(
            listOf(case(1), case(2), case(3)),
            listOf(
                vote(1, VoteChoice.GUILTY, "cand"),
                vote(2, VoteChoice.GUILTY),
                vote(3, VoteChoice.GUILTY),
            ),
        )

        val session = service.start(1L, "cand")

        assertThat(session.questions.map { it.caseId }).doesNotContain(1L)
    }

    @Test
    fun `too few askable cases refuses the sitting rather than shortening it`() {
        // A five-question paper scored against an eight-question pass mark is
        // not the same test. Transient, and nothing is spent.
        stubDraw(listOf(case(1)), listOf(vote(1, VoteChoice.GUILTY)))

        assertThatThrownBy { service.start(1L, "cand") }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.code).isEqualTo(ApiErrorCode.CALIBRATION_NO_CASES)
            }
    }

    @Test
    fun `a case with no sealed votes at all is not evidence of agreement`() {
        stubDraw(listOf(case(1), case(2)), emptyList())

        assertThatThrownBy { service.start(1L, "cand") }
            .isInstanceOf(CodedApiException::class.java)
    }

    @Test
    fun `the answer is scored against the verdict as it stood when it was asked`() {
        val session =
            CalibrationSession(
                id = 7L,
                userId = 1L,
                attempt = 1,
                startedAt = Date.from(Instant.now().minusSeconds(60)),
                expiresAt = Date.from(Instant.now().plusSeconds(600)),
                questionsAsked = 2,
                passMark = 2,
            )

        stubClose(session)
        given(answerRepository.findAllBySessionIdOrderByPositionAsc(7L)).willReturn(
            listOf(
                CalibrationAnswer(id = 1L, sessionId = 7L, caseId = 1L, position = 1, expected = Verdict.GUILTY),
                CalibrationAnswer(id = 2L, sessionId = 7L, caseId = 2L, position = 2, expected = Verdict.NOT_GUILTY),
            ),
        )
        given(answerRepository.saveAll(nn(any<List<CalibrationAnswer>>()))).willAnswer { it.getArgument(0) }

        val result =
            service.submit(
                1L,
                7L,
                listOf(
                    CalibrationAnswerRequest(1, VoteChoice.GUILTY),
                    CalibrationAnswerRequest(2, VoteChoice.NOT_GUILTY),
                ),
            )

        assertThat(result.score).isEqualTo(2)
        assertThat(result.passed).isTrue()
        // The source cases were never re-read at scoring time — an appeal
        // overturning one mid-sitting must not mark the candidate wrong.
        org.mockito.Mockito.verify(caseRepository, org.mockito.Mockito.never()).findAllById(nn(any()))
    }

    @Test
    fun `an abstention is neither right nor wrong, and does not score`() {
        val session =
            CalibrationSession(
                id = 7L,
                userId = 1L,
                attempt = 1,
                startedAt = Date.from(Instant.now().minusSeconds(60)),
                expiresAt = Date.from(Instant.now().plusSeconds(600)),
                questionsAsked = 2,
                passMark = 2,
            )

        stubClose(session)
        given(answerRepository.findAllBySessionIdOrderByPositionAsc(7L)).willReturn(
            listOf(
                CalibrationAnswer(id = 1L, sessionId = 7L, caseId = 1L, position = 1, expected = Verdict.GUILTY),
                CalibrationAnswer(id = 2L, sessionId = 7L, caseId = 2L, position = 2, expected = Verdict.GUILTY),
            ),
        )
        given(answerRepository.saveAll(nn(any<List<CalibrationAnswer>>()))).willAnswer { it.getArgument(0) }

        val result =
            service.submit(
                1L,
                7L,
                listOf(
                    CalibrationAnswerRequest(1, VoteChoice.GUILTY),
                    CalibrationAnswerRequest(2, VoteChoice.ABSTAIN),
                ),
            )

        assertThat(result.score).isEqualTo(1)
        assertThat(result.passed).isFalse()
    }

    @Test
    fun `a sitting that ran out scores zero and starts the cooldown`() {
        val lapsed =
            CalibrationSession(
                id = 7L,
                userId = 1L,
                attempt = 1,
                startedAt = Date.from(Instant.now().minus(Duration.ofHours(2))),
                expiresAt = Date.from(Instant.now().minus(Duration.ofHours(1))),
                questionsAsked = 2,
                passMark = 2,
            )

        given(sessionRepository.findFirstByUserIdOrderByStartedAtDesc(1L)).willReturn(lapsed)
        given(sessionRepository.existsByUserIdAndPassedTrue(1L)).willReturn(false)
        stubClose(lapsed)

        val state = service.state(1L)!!

        assertThat(state.score).isEqualTo(0)
        assertThat(state.passed).isFalse()
        assertThat(state.retakeAvailableAt).isNotNull()
        // No scheduler: the lazy settle on the next read is what makes an
        // abandoned tab cost an attempt rather than being a free retry.
        assertThat(state.liveSessionId).isNull()
    }

    // The candidate pressing submit and a read of their state can reach the
    // same session at the moment it runs out. Whoever gets there first wins,
    // and the loser reads what the winner wrote rather than overwriting it.
    @Test
    fun `a session already closed as lapsed is not re-scored by a late submit`() {
        val session =
            CalibrationSession(
                id = 7L,
                userId = 1L,
                attempt = 1,
                startedAt = Date.from(Instant.now().minusSeconds(600)),
                expiresAt = Date.from(Instant.now().plusSeconds(600)),
                questionsAsked = 2,
                passMark = 2,
            )

        stubClose(session)
        given(answerRepository.findAllBySessionIdOrderByPositionAsc(7L)).willReturn(
            listOf(
                CalibrationAnswer(id = 1L, sessionId = 7L, caseId = 1L, position = 1, expected = Verdict.GUILTY),
                CalibrationAnswer(id = 2L, sessionId = 7L, caseId = 2L, position = 2, expected = Verdict.GUILTY),
            ),
        )
        given(answerRepository.saveAll(nn(any<List<CalibrationAnswer>>()))).willAnswer { it.getArgument(0) }

        // The other side closes it first, at zero.
        sessionRepository.close(7L, session.expiresAt, 0, false)

        // Refused rather than re-scored: a closed sitting is closed, and the
        // conditional update behind it means a submit that slipped past this
        // guard would still write nothing.
        assertThatThrownBy {
            service.submit(
                1L,
                7L,
                listOf(
                    CalibrationAnswerRequest(1, VoteChoice.GUILTY),
                    CalibrationAnswerRequest(2, VoteChoice.GUILTY),
                ),
            )
        }.hasMessageContaining("already been submitted")

        assertThat(sessionRepository.close(7L, session.expiresAt, 2, true)).isEqualTo(0)
    }

    @Test
    fun `a sitting still open is resumed rather than redrawn`() {
        val live =
            CalibrationSession(
                id = 7L,
                userId = 1L,
                attempt = 1,
                startedAt = Date.from(Instant.now().minusSeconds(60)),
                expiresAt = Date.from(Instant.now().plusSeconds(600)),
                questionsAsked = 2,
                passMark = 2,
            )

        given(sessionRepository.findFirstByUserIdOrderByStartedAtDesc(1L)).willReturn(live)
        given(sessionRepository.existsByUserIdAndPassedTrue(1L)).willReturn(false)
        given(answerRepository.findAllBySessionIdOrderByPositionAsc(7L)).willReturn(
            listOf(CalibrationAnswer(id = 1L, sessionId = 7L, caseId = 1L, position = 1, expected = Verdict.GUILTY)),
        )
        given(caseRepository.findAllById(nn(any()))).willReturn(listOf(case(1)))

        val session = service.start(1L, "cand")

        assertThat(session.sessionId).isEqualTo(7L)
        // Nothing new was drawn, so nothing new was saved.
        org.mockito.Mockito.verify(sessionRepository, org.mockito.Mockito.never())
            .save(nn(any(CalibrationSession::class.java)))
    }

    @Test
    fun `a cooldown that has not lifted refuses a fresh sitting`() {
        val failed =
            CalibrationSession(
                id = 7L,
                userId = 1L,
                attempt = 1,
                startedAt = Date.from(Instant.now().minus(Duration.ofHours(2))),
                expiresAt = Date.from(Instant.now().minus(Duration.ofHours(1))),
                submittedAt = Date.from(Instant.now().minus(Duration.ofHours(1))),
                score = 0,
                questionsAsked = 2,
                passMark = 2,
            )

        given(sessionRepository.findFirstByUserIdOrderByStartedAtDesc(1L)).willReturn(failed)
        given(sessionRepository.existsByUserIdAndPassedTrue(1L)).willReturn(false)

        assertThatThrownBy { service.start(1L, "cand") }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.code).isEqualTo(ApiErrorCode.CALIBRATION_COOLDOWN)
            }
    }

    @Test
    fun `a pass is standing, and there is nothing to sit again`() {
        given(sessionRepository.existsByUserIdAndPassedTrue(1L)).willReturn(true)

        assertThatThrownBy { service.start(1L, "cand") }.hasMessageContaining("already passed")
        assertThat(service.hasPassed(1L)).isTrue()
    }

    @Test
    fun `somebody else's sitting cannot be submitted`() {
        val session =
            CalibrationSession(
                id = 7L,
                userId = 2L,
                attempt = 1,
                startedAt = Date(),
                expiresAt = Date.from(Instant.now().plusSeconds(600)),
                questionsAsked = 2,
                passMark = 2,
            )

        given(sessionRepository.findById(7L)).willReturn(Optional.of(session))

        assertThatThrownBy { service.submit(1L, 7L, emptyList()) }.hasMessageContaining("not yours")
    }

    @Test
    fun `never having sat reports no state at all`() {
        given(sessionRepository.findFirstByUserIdOrderByStartedAtDesc(1L)).willReturn(null)

        assertThat(service.state(1L)).isNull()
    }

}
