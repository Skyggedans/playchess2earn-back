package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.tribunal.dto.CalibrationAnswerRequest
import com.playchess2earn.chess.tribunal.dto.CalibrationQuestionDto
import com.playchess2earn.chess.tribunal.dto.CalibrationResultDto
import com.playchess2earn.chess.tribunal.dto.CalibrationSessionDto
import com.playchess2earn.chess.tribunal.dto.CalibrationStateDto
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.Date

/**
 * The calibration test a would-be moderator sits before the role is granted.
 *
 * The paper is drawn from cases the Tribunal has already decided UNANIMOUSLY:
 * those are the ones where "the right answer" is a claim the platform can
 * actually stand behind. The candidate sees the same public text a panel saw —
 * type, title, evidence, stake — and never the verdict, the panel or the
 * dossier. A candidate who could read the answer is not being tested.
 *
 * There is no scheduler behind this. A sitting that runs out is scored lazily
 * as a failed attempt on the next read: `TribunalTimeoutSchedule` exists for
 * cases because a case has other parties waiting on it, and a calibration
 * session has nobody.
 */
@Service
class CalibrationService(
    private val sessionRepository: CalibrationSessionRepository,
    private val answerRepository: CalibrationAnswerRepository,
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val tribunalVoteRepository: TribunalVoteRepository,
    private val props: TribunalModeratorProperties,
) {
    /** Whether [userId] has ever passed. A pass is standing and never expires. */
    @Transactional(readOnly = true)
    fun hasPassed(userId: Long): Boolean = sessionRepository.existsByUserIdAndPassedTrue(userId)

    /**
     * Where the candidate stands, scoring a lapsed sitting on the way past.
     *
     * Not read-only for that reason: the lazy scoring is a write, and doing it
     * here rather than in a sweeper is what keeps the cooldown honest without a
     * scheduler.
     */
    @Transactional
    fun state(userId: Long): CalibrationStateDto? {
        val latest = settleLapsed(sessionRepository.findFirstByUserIdOrderByStartedAtDesc(userId)) ?: return null
        val now = Date.from(Instant.now())
        val isLive = latest.isLive(now)

        return CalibrationStateDto(
            attempt = latest.attempt,
            questionsAsked = latest.questionsAsked,
            passMark = latest.passMark,
            score = latest.score,
            passed = sessionRepository.existsByUserIdAndPassedTrue(userId),
            submittedAt = latest.submittedAt?.time,
            retakeAvailableAt = retakeAvailableAt(latest)?.time,
            liveSessionId = if (isLive) latest.id else null,
            liveExpiresAt = if (isLive) latest.expiresAt.time else null,
        )
    }

    /**
     * Starts a sitting, or hands back the one already in flight.
     *
     * Resuming rather than redrawing is the point: a candidate who reloaded the
     * page mid-test would otherwise get a fresh paper and a spent attempt.
     */
    @Transactional
    fun start(userId: Long, nickname: String): CalibrationSessionDto {
        if (hasPassed(userId)) {
            throw ApiException(HttpStatus.CONFLICT, "You have already passed the calibration test")
        }

        val latest = settleLapsed(sessionRepository.findFirstByUserIdOrderByStartedAtDesc(userId))
        val now = Date.from(Instant.now())

        if (latest != null && latest.isLive(now)) return sessionDto(latest)

        retakeAvailableAt(latest)?.takeIf { it.after(now) }?.let {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.CALIBRATION_COOLDOWN,
                "You can sit the calibration test again after ${it.toInstant()}",
            )
        }

        val paper = drawPaper(nickname)

        val session =
            sessionRepository.save(
                CalibrationSession(
                    userId = userId,
                    attempt = (latest?.attempt ?: 0) + 1,
                    startedAt = now,
                    expiresAt = Date.from(now.toInstant().plus(props.calibrationWindow)),
                    questionsAsked = paper.size,
                    passMark = props.calibrationPassMark,
                ),
            )

        answerRepository.saveAll(
            paper.mapIndexed { index, case ->
                CalibrationAnswer(
                    sessionId = session.id!!,
                    caseId = case.id!!,
                    position = index + 1,
                    expected = case.verdict!!,
                )
            },
        )

        return sessionDto(session)
    }

    /** Scores a sitting. Answering twice is refused rather than re-scored. */
    @Transactional
    fun submit(userId: Long, sessionId: Long, answers: List<CalibrationAnswerRequest>): CalibrationResultDto {
        val session = load(sessionId, userId)
        val now = Date.from(Instant.now())

        if (session.submittedAt != null) {
            throw ApiException(HttpStatus.CONFLICT, "This calibration test has already been submitted")
        }

        if (session.hasLapsed(now)) {
            val lapsed = settleLapsed(session)!!

            return resultOf(lapsed)
        }

        val byPosition = answers.associateBy { it.position }

        val scored =
            answerRepository.findAllBySessionIdOrderByPositionAsc(sessionId).map { row ->
                val given = byPosition[row.position]?.choice

                row.copy(answer = given, correct = agrees(given, row.expected))
            }

        answerRepository.saveAll(scored)

        val score = scored.count { it.correct == true }

        // Conditional, not a blind save: a read of this user's state can settle
        // the same session as lapsed at the same moment, and last-write-wins
        // there would either credit a lapsed paper or zero a real one. Zero
        // rows means the other side got there first, so re-read theirs.
        val _ = sessionRepository.close(sessionId, now, score, score >= session.passMark)

        return resultOf(reload(sessionId))
    }

    /**
     * The paper: [TribunalModeratorProperties.calibrationQuestions] cases the
     * candidate had no hand in, each decided by a panel that was unanimous.
     *
     * Too few of those and the sitting is refused outright rather than shortened
     * — a five-question test scored against an eight-question pass mark is not
     * the same test. The refusal is the `APPEAL_NO_REVIEWERS` shape: transient,
     * nothing spent, "try again later".
     */
    private fun drawPaper(nickname: String): List<TribunalCase> {
        val candidates = tribunalCaseRepository.findCalibrationCandidates(nickname)

        if (candidates.isEmpty()) throw noCases()

        val votes = tribunalVoteRepository.findAllByCaseIdIn(candidates.mapNotNull { it.id }).groupBy { it.caseId }

        val usable =
            candidates.filter { case ->
                val sealed = votes[case.id].orEmpty().filter { it.sealedAt != null }

                sealed.isNotEmpty() &&
                    sealed.none { it.reviewerNickname == nickname } &&
                    sealed.all { agrees(it.vote, case.verdict) }
            }

        if (usable.size < props.calibrationQuestions) throw noCases()

        // Newest first, so the paper reflects how the panel judges today rather
        // than how it judged a year ago. Deterministic on purpose: two
        // candidates sitting the same day get the same paper, which is what
        // makes their scores comparable.
        return usable
            .sortedByDescending { it.resolvedAt?.time ?: 0L }
            .take(props.calibrationQuestions)
    }

    /**
     * Scores a sitting that ran out unanswered as a failed attempt.
     *
     * Zero rather than "whatever was answered so far": nothing is stored until
     * submit, so there is nothing partial to credit, and starting the cooldown
     * is what stops an abandoned tab from being a free retry.
     */
    private fun settleLapsed(session: CalibrationSession?): CalibrationSession? {
        if (session == null) return session

        if (!session.hasLapsed(Date.from(Instant.now()))) return session

        val sessionId = session.id!!

        // Zero rows means a submission won the race; the re-read below shows whose it is.
        val _ = sessionRepository.close(sessionId, session.expiresAt, 0, false)

        return reload(sessionId)
    }

    private fun reload(sessionId: Long): CalibrationSession =
        sessionRepository
            .findById(sessionId)
            .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No calibration session with id $sessionId") }

    private fun retakeAvailableAt(session: CalibrationSession?): Date? {
        val submitted = session?.submittedAt ?: return null

        if (session.passed) return null

        return Date.from(submitted.toInstant().plus(props.calibrationCooldown))
    }

    private fun sessionDto(session: CalibrationSession): CalibrationSessionDto {
        val sessionId = session.id!!
        val rows = answerRepository.findAllBySessionIdOrderByPositionAsc(sessionId)
        val cases = tribunalCaseRepository.findAllById(rows.map { it.caseId }).associateBy { it.id }

        return CalibrationSessionDto(
            sessionId = sessionId,
            expiresAt = session.expiresAt.time,
            passMark = session.passMark,
            questions =
                rows.mapNotNull { row ->
                    val case = cases[row.caseId] ?: return@mapNotNull null

                    // Public fields only. Never the verdict, never the panel,
                    // never the dossier.
                    CalibrationQuestionDto(
                        position = row.position,
                        caseId = case.id!!,
                        type = case.type,
                        title = case.type.title,
                        evidence = case.evidence,
                        stake = case.stake,
                    )
                },
        )
    }

    private fun resultOf(session: CalibrationSession) =
        CalibrationResultDto(
            sessionId = session.id!!,
            score = session.score ?: 0,
            questionsAsked = session.questionsAsked,
            passMark = session.passMark,
            passed = session.passed,
            retakeAvailableAt = retakeAvailableAt(session)?.time,
        )

    private fun load(sessionId: Long, userId: Long): CalibrationSession {
        val session =
            sessionRepository
                .findById(sessionId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No calibration session with id $sessionId") }

        if (session.userId != userId) {
            throw ApiException(HttpStatus.FORBIDDEN, "That calibration session is not yours")
        }

        return session
    }

    private fun agrees(vote: VoteChoice?, verdict: Verdict?): Boolean =
        (vote == VoteChoice.GUILTY && verdict == Verdict.GUILTY) ||
            (vote == VoteChoice.NOT_GUILTY && verdict == Verdict.NOT_GUILTY)

    private fun noCases() =
        CodedApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            ApiErrorCode.CALIBRATION_NO_CASES,
            "There are not enough decided cases to draw a calibration test from right now",
        )
}
