package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.QuizAnswersDto
import com.playchess2earn.chess.sponsor.dto.QuizAttemptDto
import com.playchess2earn.chess.sponsor.dto.QuizResultDto
import com.playchess2earn.chess.sponsor.dto.SponsorQuizDto
import com.playchess2earn.chess.sponsor.dto.SponsorQuizQuestionDto
import com.playchess2earn.chess.sponsor.dto.SponsorQuizSaveDto
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.Date

/**
 * The brand's quiz: writing it, having it read, serving it, grading it.
 *
 * ### Three separate audiences, three separate shapes
 *
 * The brand sees its own answer key. A reviewer sees the same thing. A player
 * sees prompts and options and nothing else — [toAttempt] is the only shape
 * that ever reaches them, and grading happens in [grade] on this side of the
 * wire. There is no code path that puts `correctIndex` in front of a player.
 *
 * ### Review is a gate, not a team
 *
 * Nothing here creates reviewers. What it does is make an unread quiz
 * unservable and a campaign carrying one unlaunchable, so the absence of a
 * reviewer is visible rather than silently harmless.
 *
 * ### Retries are allowed; the reward is not repeatable
 *
 * A quiz is brand copy, not a skill test, so failing it and trying again is
 * fine. Paying twice is not, and that is held where every other mission holds
 * it: the unique constraint on the claim.
 */
@Service
@Transactional(readOnly = true)
class SponsorQuizService(
    private val quizRepository: SponsorQuizRepository,
    private val questionRepository: SponsorQuizQuestionRepository,
    private val missionRepository: SponsorMissionRepository,
    private val promoCodeRepository: SponsorPromoCodeRepository,
    private val missionService: MissionService,
    private val resolver: MissionCandidateResolver,
    private val guard: SponsorGuard,
) {
    /** The brand's own view, answer key included — it wrote them. */
    /**
     * The quiz behind one of the brand's missions, as its author sees it.
     *
     * A mission nobody has written a quiz for yet answers with an empty draft
     * rather than a 404: the mission is real, the quiz is simply blank, and
     * making the author's own first visit an error case would mean every client
     * had to read "not found" as "start writing".
     */
    fun forBrand(slug: String, userId: Long, missionId: Long): SponsorQuizDto {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)
        val mission = requireMission(access.sponsor.id!!, missionId)
        val quiz = quizRepository.findByMissionId(missionId)
            ?: return SponsorQuizDto(
                missionId = missionId,
                title = "",
                status = SponsorQuizStatus.DRAFT.name,
                passScore = 1,
                editable = true,
                codesLeft = promoCodeRepository.countByMissionIdAndClaimedByUserIdIsNull(missionId),
                codesTotal = promoCodeRepository.countByMissionId(missionId),
            )

        return toBrandDto(quiz, mission)
    }

    /**
     * Writes the quiz, wholesale.
     *
     * Questions are replaced rather than merged: a partial edit of an ordered
     * list with an answer key in it is a way to end up with a question pointing
     * at an option that moved.
     *
     * Any edit returns the quiz to DRAFT. Approval is of *this text*, and an
     * approval that survived a rewrite would approve something nobody read.
     */
    @Transactional
    fun save(slug: String, userId: Long, missionId: Long, dto: SponsorQuizSaveDto): SponsorQuizDto {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)
        val mission = requireMission(access.sponsor.id!!, missionId)

        if (mission.template != MissionTemplate.BRAND_QUIZ) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That mission is not a quiz")
        }

        if (!mission.campaign.status.isEditable) {
            throw ApiException(HttpStatus.CONFLICT, "A launched campaign's missions are fixed")
        }

        if (dto.questions.isEmpty()) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A quiz needs at least one question")
        }

        dto.questions.forEachIndexed { index, question ->
            if (question.options.size < 2) {
                throw ApiException(HttpStatus.BAD_REQUEST, "Question ${index + 1} needs at least two options")
            }

            if (question.correctIndex !in question.options.indices) {
                throw ApiException(HttpStatus.BAD_REQUEST, "Question ${index + 1} points at no option")
            }

            if (question.options.any { it.contains('\n') }) {
                throw ApiException(HttpStatus.BAD_REQUEST, "An option cannot span lines")
            }
        }

        if (dto.passScore > dto.questions.size) {
            throw ApiException(HttpStatus.BAD_REQUEST, "The pass mark is above the number of questions")
        }

        val existing = quizRepository.findByMissionId(missionId)

        val quiz = quizRepository.save(
            existing?.copy(
                title = dto.title.trim(),
                status = SponsorQuizStatus.DRAFT,
                passScore = dto.passScore,
                reviewNote = null,
                reviewedAt = null,
                reviewedByUserId = null,
            ) ?: SponsorQuiz(
                mission = mission,
                title = dto.title.trim(),
                status = SponsorQuizStatus.DRAFT,
                passScore = dto.passScore,
            ),
        )

        questionRepository.deleteAllByQuizId(quiz.id!!)

        dto.questions.forEachIndexed { index, question ->
            questionRepository.save(
                SponsorQuizQuestion(
                    quiz = quiz,
                    position = index,
                    prompt = question.prompt.trim(),
                    options = question.options.joinToString("\n") { it.trim() },
                    correctIndex = question.correctIndex,
                ),
            )
        }

        return toBrandDto(quiz, mission)
    }

    /** Hands it to whoever reads these. Still invisible to players. */
    @Transactional
    fun submitForReview(slug: String, userId: Long, missionId: Long): SponsorQuizDto {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)
        val mission = requireMission(access.sponsor.id!!, missionId)
        val quiz = requireQuiz(missionId)

        if (!quiz.status.isEditable) {
            throw ApiException(HttpStatus.CONFLICT, "This quiz is already with a reviewer")
        }

        return toBrandDto(
            quizRepository.save(quiz.copy(status = SponsorQuizStatus.PENDING_REVIEW, reviewNote = null)),
            mission,
        )
    }

    /** Everything waiting to be read. Admin only — see the controller. */
    fun pending(): List<SponsorQuizDto> = quizRepository
        .findPendingWithBrand(SponsorQuizStatus.PENDING_REVIEW)
        .map {
            val brand = it.mission.campaign.sponsor

            toBrandDto(it, it.mission).copy(brandSlug = brand.slug, brandName = brand.name)
        }

    @Transactional
    fun approve(missionId: Long, adminUserId: Long): SponsorQuizDto {
        val quiz = requireQuiz(missionId)

        return decide(quiz, SponsorQuizStatus.APPROVED, adminUserId, null)
    }

    @Transactional
    fun reject(missionId: Long, adminUserId: Long, note: String?): SponsorQuizDto {
        val quiz = requireQuiz(missionId)

        return decide(quiz, SponsorQuizStatus.REJECTED, adminUserId, note?.trim()?.takeIf { it.isNotEmpty() })
    }

    /**
     * The quiz as a player is served it.
     *
     * Refuses on anything but an approved quiz on a running mission the player
     * is eligible for — an ineligible one is a 404 rather than a 403, because a
     * farm account should not learn that a mission it cannot earn from exists.
     */
    fun attempt(userId: Long, missionId: Long): QuizAttemptDto {
        val mission = missionRepository.findById(missionId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such quiz")

        val quiz = quizRepository.findByMissionId(missionId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such quiz")

        requirePlayable(mission, quiz, userId)

        return QuizAttemptDto(
            missionId = missionId,
            title = quiz.title,
            passScore = quiz.passScore,
            questions = questionRepository
                .findAllByQuizIdOrderByPositionAsc(quiz.id!!)
                // No correctIndex. This is the shape that reaches a player.
                .map { SponsorQuizQuestionDto(prompt = it.prompt, options = it.optionList) },
        )
    }

    /**
     * Marks an attempt, and on a pass tells the mission.
     *
     * A wrong answer count comes back, never which ones — a quiz that told you
     * where you went wrong could be brute-forced one question at a time.
     */
    @Transactional
    fun grade(userId: Long, missionId: Long, dto: QuizAnswersDto): QuizResultDto {
        val mission = missionRepository.findById(missionId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such quiz")

        val quiz = quizRepository.findByMissionId(missionId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such quiz")

        requirePlayable(mission, quiz, userId)

        val questions = questionRepository.findAllByQuizIdOrderByPositionAsc(quiz.id!!)

        val correct = questions.withIndex().count { (index, question) ->
            dto.answers.getOrNull(index) == question.correctIndex
        }

        val isPassed = correct >= quiz.passScore

        if (isPassed) {
            missionService.record(
                MissionSignal(
                    kind = MissionSignalKind.QUIZ_PASSED,
                    userId = userId,
                    value = 1,
                    occurredAt = Instant.now(),
                ),
            )
        }

        return QuizResultDto(passed = isPassed, correct = correct, passScore = quiz.passScore)
    }

    /** Whether every quiz in this campaign has been read and allowed. */
    fun unreviewedIn(campaignId: Long): List<String> = missionRepository
        .findAllByCampaignIdOrderByIdAsc(campaignId)
        .filter { it.template.needsReview }
        .filterNot { quizRepository.findByMissionId(it.id!!)?.status?.isServable == true }
        .map { it.template.name }

    private fun decide(
        quiz: SponsorQuiz,
        status: SponsorQuizStatus,
        adminUserId: Long,
        note: String?,
    ): SponsorQuizDto {
        if (quiz.status != SponsorQuizStatus.PENDING_REVIEW) {
            throw ApiException(HttpStatus.CONFLICT, "That quiz is not waiting to be read")
        }

        return toBrandDto(
            quizRepository.save(
                quiz.copy(
                    status = status,
                    reviewNote = note,
                    reviewedAt = Date(),
                    reviewedByUserId = adminUserId,
                ),
            ),
            quiz.mission,
        )
    }

    private fun requirePlayable(mission: SponsorMission, quiz: SponsorQuiz, userId: Long) {
        if (!quiz.status.isServable) throw ApiException(HttpStatus.NOT_FOUND, "No such quiz")
        if (!mission.status.isOpen) throw ApiException(HttpStatus.CONFLICT, "This mission is over")

        val candidate = resolver.resolve(userId, mission.tournamentId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such quiz")

        if (!MissionEligibility.evaluate(mission, candidate, java.time.Instant.now()).isEligible) {
            // 404 and not 403: a farm account must not learn that a mission it
            // cannot earn from exists.
            throw ApiException(HttpStatus.NOT_FOUND, "No such quiz")
        }
    }

    private fun requireMission(sponsorId: Long, missionId: Long): SponsorMission {
        val mission = missionRepository.findById(missionId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such mission")

        if (mission.campaign.sponsor.id != sponsorId) {
            throw ApiException(HttpStatus.NOT_FOUND, "No such mission")
        }

        return mission
    }

    private fun requireQuiz(missionId: Long): SponsorQuiz = quizRepository.findByMissionId(missionId)
        ?: throw ApiException(HttpStatus.NOT_FOUND, "That mission has no quiz yet")

    private fun toBrandDto(quiz: SponsorQuiz, mission: SponsorMission): SponsorQuizDto = SponsorQuizDto(
        missionId = mission.id!!,
        title = quiz.title,
        status = quiz.status.name,
        passScore = quiz.passScore,
        editable = quiz.status.isEditable && mission.campaign.status.isEditable,
        reviewNote = quiz.reviewNote,
        questions = questionRepository.findAllByQuizIdOrderByPositionAsc(quiz.id!!).map {
            SponsorQuizQuestionDto(
                prompt = it.prompt,
                options = it.optionList,
                correctIndex = it.correctIndex,
            )
        },
        codesLeft = promoCodeRepository.countByMissionIdAndClaimedByUserIdIsNull(mission.id!!),
        codesTotal = promoCodeRepository.countByMissionId(mission.id!!),
    )
}
