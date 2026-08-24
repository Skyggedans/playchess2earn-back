package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserGameStatsProvider
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.copy
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt


/**
 * Moderator membership (the `MODERATOR` role) and the eligibility that gates it.
 * Eligibility is recomputed live from reputation + game stats + account age;
 * becoming a moderator grants the role, which takes effect immediately since the
 * JWT filter reads roles from the DB per request. Reviewer accuracy is the
 * agreement rate between a reviewer's sealed votes and the resolved verdicts.
 */
@Service
class TribunalModeratorService(
    private val userRepository: UserRepository,
    private val userGameStatsProvider: UserGameStatsProvider,
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val tribunalVoteRepository: TribunalVoteRepository,
    private val calibrationSessionRepository: CalibrationSessionRepository,
    private val moderatorBondRepository: ModeratorBondRepository,
    private val props: TribunalModeratorProperties,
) {
    fun isModerator(userId: Long): Boolean = UserRole.MODERATOR in load(userId).roles

    fun isEligible(userId: Long): Boolean = eligibility(userId).meetsAll

    fun eligibility(userId: Long): EligibilitySnapshot {
        val user = load(userId)
        val latest = calibrationSessionRepository.findFirstByUserIdOrderByStartedAtDesc(userId)

        return EligibilitySnapshot(
            reputationHave = user.reputation,
            reputationNeed = props.minReputation,
            gamesHave = userGameStatsProvider.statsFor(userId).gamesCompleted,
            gamesNeed = props.minGames,
            accountAgeMonthsHave = accountAgeMonths(user),
            accountAgeMonthsNeed = props.minAccountAgeMonths,
            calibrationPassed = calibrationSessionRepository.existsByUserIdAndPassedTrue(userId),
            calibrationScore = latest?.score,
            calibrationPassMark = props.calibrationPassMark,
            calibrationQuestions = props.calibrationQuestions,
            bondHeldUsd = bondHeldUsd(userId),
            bondRequiredUsd = props.bondUsd,
        )
    }

    /**
     * Grants the role, once all five requirements hold.
     *
     * Three refusals rather than one: each is a different sentence to the
     * candidate and a different next step — wait, sit the test, post the bond.
     * That is the doctrine `AppealBlockReason` states in writing ("never a
     * generic no").
     */
    @Transactional
    fun becomeModerator(userId: Long): User {
        val user = load(userId)

        if (UserRole.MODERATOR in user.roles) return user

        val snapshot = eligibility(userId)

        if (!snapshot.meetsBaseline) {
            throw ApiException(HttpStatus.FORBIDDEN, "Not eligible to become a moderator")
        }

        if (!snapshot.calibrationPassed) {
            throw CodedApiException(
                HttpStatus.FORBIDDEN,
                ApiErrorCode.CALIBRATION_REQUIRED,
                "Pass the calibration test first",
            )
        }

        if (snapshot.bondHeldUsd < snapshot.bondRequiredUsd) {
            throw CodedApiException(
                HttpStatus.FORBIDDEN,
                ApiErrorCode.BOND_REQUIRED,
                "Post the good-faith bond first",
            )
        }

        return userRepository.save(user.copy(roles = user.roles + UserRole.MODERATOR))
    }

    /**
     * Read straight off the bond row rather than through `ModeratorBondService`.
     *
     * That service depends on this one (retirement asks for the accuracy), so
     * reaching back the other way would be a cycle between two beans.
     */
    private fun bondHeldUsd(userId: Long): BigDecimal =
        moderatorBondRepository
            .findByUserId(userId)
            ?.takeIf { it.state == ModeratorBondState.HELD }
            ?.amountUsd
            ?: BigDecimal.ZERO

    /** The Tribunal reviewer pool — nicknames holding the MODERATOR role. */
    fun moderatorNicknames(): List<String> = userRepository.findNicknamesByRole(UserRole.MODERATOR)

    /** How often [nickname]'s sealed votes matched the resolved verdict (abstains
     *  excluded); null with no judged votes yet. */
    fun accuracyPct(nickname: String): Int? {
        val votes = tribunalVoteRepository
            .findAllByReviewerNickname(nickname)
            .filter { it.sealedAt != null && it.vote != null && it.vote != VoteChoice.ABSTAIN }

        if (votes.isEmpty()) return null

        val verdicts = resolvedVerdicts(votes.map { it.caseId })
        val judged = votes.filter { verdicts.containsKey(it.caseId) }

        if (judged.isEmpty()) return null

        val agreements = judged.count { agrees(it.vote, verdicts[it.caseId]) }

        return (agreements * 100.0 / judged.size).roundToInt()
    }

    /** Number of resolved cases [nickname] sealed a vote on. */
    fun reviewedCount(nickname: String): Int {
        val caseIds = tribunalVoteRepository
            .findAllByReviewerNickname(nickname)
            .filter { it.sealedAt != null }
            .map { it.caseId }

        return resolvedVerdicts(caseIds).size
    }

    /**
     * The verdicts a reviewer's votes are scored against.
     *
     * Timed-out cases are excluded on purpose. A case the sweeper closed reached
     * a verdict because the clock ran out, not because a panel agreed — scoring
     * anyone against it would mark down every reviewer who did their job on a
     * case the others never finished.
     */
    private fun resolvedVerdicts(caseIds: List<Long>): Map<Long, Verdict> =
        tribunalCaseRepository
            .findAllById(caseIds.distinct())
            .filter { it.status == CaseStatus.RESOLVED && it.verdict != null && !it.timedOut }
            .associate { it.id!! to it.verdict!! }

    private fun agrees(vote: VoteChoice?, verdict: Verdict?): Boolean =
        (vote == VoteChoice.GUILTY && verdict == Verdict.GUILTY) ||
            (vote == VoteChoice.NOT_GUILTY && verdict == Verdict.NOT_GUILTY)

    private fun accountAgeMonths(user: User): Int {
        val created = user.createdAt?.toInstant() ?: return 0

        return ChronoUnit.MONTHS
            .between(created.atZone(ZoneOffset.UTC), Instant.now().atZone(ZoneOffset.UTC))
            .toInt()
    }

    private fun load(userId: Long): User = userRepository
        .findById(userId)
        .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No user with id $userId") }
}
