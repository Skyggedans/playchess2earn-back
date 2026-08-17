package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.chat.ChatModerationService
import com.playchess2earn.chess.reputation.AccountLockService
import com.playchess2earn.chess.reputation.ChatMuteService
import com.playchess2earn.chess.reputation.ReputationService
import com.playchess2earn.chess.reputation.ReputationSource
import com.playchess2earn.chess.shared.event.TribunalCaseOpenedEvent
import com.playchess2earn.chess.shared.event.TribunalVerdictEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Write side of the Tribunal. Opens a case (from a complaint or auto-detection),
 * assigns up to [TribunalProperties.panelSize] random eligible reviewers
 * (excluding the accused and anyone they faced in the exclusion window), records
 * sealed blind votes, and resolves once every reviewer has voted: a
 * [TribunalProperties.verdictThreshold]-majority sets the verdict (GUILTY applies
 * the case type's reputation penalty via [ReputationService]); a split escalates.
 */
@Service
class TribunalService(
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val tribunalVoteRepository: TribunalVoteRepository,
    private val moderatorService: TribunalModeratorService,
    private val userRepository: UserRepository,
    private val gameRepository: GameRepository,
    private val reputationService: ReputationService,
    private val accountLockService: AccountLockService,
    private val chatMuteService: ChatMuteService,
    private val chatModerationService: ChatModerationService,
    private val eventPublisher: ApplicationEventPublisher,
    private val props: TribunalProperties,
) {
    /**
     * Open a case from a player report. Free-text reports map to CHAT_ABUSE (the
     * clean follow-up is a reported `type` on the complaint). Deduped: one open
     * report-case per accused at a time — returns null when one already stands.
     */
    @Transactional
    fun openCaseFromComplaint(
        complaintId: Long,
        gameId: String,
        accusedNickname: String,
        reporterNickname: String,
        reason: String,
    ): TribunalCase? {
        val hasOpenCase =
            tribunalCaseRepository.existsByAccusedNicknameAndTypeAndStatus(
                accusedNickname,
                TribunalCaseType.CHAT_ABUSE,
                CaseStatus.OPEN,
            )

        if (hasOpenCase) return null

        return openCase(
            type = TribunalCaseType.CHAT_ABUSE,
            gameId = gameId,
            complaintId = complaintId,
            accusedNickname = accusedNickname,
            reporterNickname = reporterNickname,
            evidence = reason,
            stake = null,
        )
    }

    /**
     * Open a case from a reported chat message.
     *
     * Distinct from [openCaseFromComplaint] because a complaint is game-scoped —
     * it validates that both parties played the same board, which is false for a
     * spectator reporting a message — and because the evidence here is the text
     * itself rather than a game to replay. Hence `gameId = null`, which
     * [TribunalCase] has always allowed.
     *
     * Deduped on the same terms: one open CHAT_ABUSE case per accused at a time,
     * so a room that turns on somebody produces one review rather than forty.
     */
    @Transactional
    fun openChatAbuseCase(
        accusedNickname: String,
        reporterNickname: String,
        evidence: String,
    ): TribunalCase? {
        val hasOpenCase =
            tribunalCaseRepository.existsByAccusedNicknameAndTypeAndStatus(
                accusedNickname,
                TribunalCaseType.CHAT_ABUSE,
                CaseStatus.OPEN,
            )

        if (hasOpenCase) return null

        return openCase(
            type = TribunalCaseType.CHAT_ABUSE,
            gameId = null,
            complaintId = null,
            accusedNickname = accusedNickname,
            reporterNickname = reporterNickname,
            evidence = evidence,
            stake = null,
        )
    }

    @Transactional
    fun openEngineAssistanceCase(
        gameId: String?,
        accusedNickname: String,
        evidence: String,
        stake: BigDecimal?,
    ): TribunalCase =
        openCase(
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            gameId = gameId,
            complaintId = null,
            accusedNickname = accusedNickname,
            reporterNickname = null,
            evidence = evidence,
            stake = stake,
        )

    /**
     * Opens a case from a collusion finding.
     *
     * Only ever called by an admin acting on a reviewed finding — never by the
     * detector. Collusion evidence includes account linkage, and a panel of
     * ordinary players cannot be shown that, so a human has to decide what the
     * panel is being asked before there is a panel.
     *
     * A win-trading pair becomes two cases sharing one [findingId]. They are
     * drawn independently and vote blind, so they **can disagree**; the shared id
     * is what lets a reviewer see that they were one finding.
     */
    @Transactional
    fun openCollusionCase(
        type: TribunalCaseType,
        gameId: String?,
        accusedNickname: String,
        evidence: String,
        findingId: Long?,
    ): TribunalCase =
        openCase(
            type = type,
            gameId = gameId,
            complaintId = null,
            accusedNickname = accusedNickname,
            reporterNickname = null,
            evidence = evidence,
            stake = null,
            findingId = findingId,
        )

    private fun openCase(
        type: TribunalCaseType,
        gameId: String?,
        complaintId: Long?,
        accusedNickname: String,
        reporterNickname: String?,
        evidence: String?,
        stake: BigDecimal?,
        findingId: Long? = null,
    ): TribunalCase {
        val now = Date()

        val case =
            tribunalCaseRepository.save(
                TribunalCase(
                    gameId = gameId,
                    complaintId = complaintId,
                    type = type,
                    accusedNickname = accusedNickname,
                    reporterNickname = reporterNickname,
                    evidence = evidence,
                    stake = stake,
                    status = CaseStatus.OPEN,
                    openedAt = now,
                    closesAt = Date(now.time + props.votingWindow.toMillis()),
                    findingId = findingId,
                ),
            )

        val reviewers = assignReviewers(accusedNickname)

        reviewers.forEach { nickname ->
            tribunalVoteRepository.save(TribunalVote(caseId = case.id!!, reviewerNickname = nickname))
        }

        val reviewerUserIds = reviewers.mapNotNull { userRepository.findByNickname(it)?.id }
        eventPublisher.publishEvent(TribunalCaseOpenedEvent(case.id!!, reviewerUserIds))

        return case
    }

    private fun assignReviewers(accusedNickname: String): List<String> {
        val since = Date.from(Instant.now().minus(props.opponentExclusionWindow))

        val recentOpponents =
            gameRepository
                .findOpponentNicknamesSince(accusedNickname, since)
                .filterNotNull()
                .toSet()

        return moderatorService
            .moderatorNicknames()
            .filter { it != accusedNickname && it !in recentOpponents }
            .shuffled()
            .take(props.panelSize)
    }

    @Transactional
    fun castVote(
        voterNickname: String,
        caseId: Long,
        choice: VoteChoice,
        rationale: String,
    ) {
        val case =
            tribunalCaseRepository
                .findById(caseId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No case with id $caseId") }

        if (case.status != CaseStatus.OPEN) {
            throw ApiException(HttpStatus.CONFLICT, "This case is not open for voting")
        }

        if (rationale.trim().length < props.minRationaleChars) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "A written rationale of at least ${props.minRationaleChars} characters is required",
            )
        }

        val vote =
            tribunalVoteRepository.findByCaseIdAndReviewerNickname(caseId, voterNickname)
                ?: throw ApiException(HttpStatus.FORBIDDEN, "You are not assigned to this case")

        if (vote.sealedAt != null) {
            throw ApiException(HttpStatus.CONFLICT, "Your vote is already sealed")
        }

        tribunalVoteRepository.save(
            vote.copy(vote = choice, rationale = rationale.trim(), sealedAt = Date()),
        )

        maybeResolve(case)
    }

    /** Resolve once every assigned reviewer has sealed a vote. */
    private fun maybeResolve(case: TribunalCase) {
        val votes = tribunalVoteRepository.findAllByCaseId(case.id!!)

        if (votes.any { it.sealedAt == null }) return

        resolve(case, votes)
    }

    private fun resolve(
        case: TribunalCase,
        votes: List<TribunalVote>,
    ) {
        val guilty = votes.count { it.vote == VoteChoice.GUILTY }
        val notGuilty = votes.count { it.vote == VoteChoice.NOT_GUILTY }

        val verdict =
            when {
                guilty >= props.verdictThreshold -> Verdict.GUILTY
                notGuilty >= props.verdictThreshold -> Verdict.NOT_GUILTY
                else -> null
            }

        val now = Date()

        if (verdict == null) {
            tribunalCaseRepository.save(case.copy(status = CaseStatus.ESCALATED, resolvedAt = now))

            return
        }

        val accusedUserId = userRepository.findByNickname(case.accusedNickname)?.id

        tribunalCaseRepository.save(
            case.copy(
                status = CaseStatus.RESOLVED,
                verdict = verdict,
                penaltySummary = if (verdict == Verdict.GUILTY) case.type.penaltySummary else "Case dismissed",
                resolvedAt = now,
            ),
        )

        if (verdict == Verdict.GUILTY && accusedUserId != null) {
            reputationService.applyEvent(
                userId = accusedUserId,
                delta = case.type.penaltyDelta,
                reason = case.type.verdictReason,
                source = ReputationSource.TRIBUNAL,
                caseId = case.id,
            )

            lockFromVerdict(case, accusedUserId, now)
            muteFromVerdict(case, accusedUserId, now)
            hideFromVerdict(case)
        }

        if (accusedUserId != null) {
            eventPublisher.publishEvent(
                TribunalVerdictEvent(case.id!!, accusedUserId, verdict == Verdict.GUILTY),
            )
        }
    }

    /**
     * Applies [TribunalCaseType.lockPolicy]. NONE case types leave access alone.
     *
     * A direct synchronous call rather than an `@ApplicationModuleListener` on
     * [TribunalVerdictEvent]: [resolve] runs inside `castVote`'s transaction, so
     * verdict + penalty + lock either all commit or none do. The listener route
     * is async and after-commit, which would leave a real window in which the
     * verdict and the penalty are visible but the lock is not.
     *
     * [now] is the same instant written to `resolvedAt`, so the lockout screen's
     * "N days from the verdict" caption is literally true.
     */
    private fun lockFromVerdict(
        case: TribunalCase,
        accusedUserId: Long,
        now: Date,
    ) {
        val until =
            when (case.type.lockPolicy) {
                TribunalLockPolicy.NONE -> {
                    return
                }

                TribunalLockPolicy.PERMANENT -> {
                    null
                }

                TribunalLockPolicy.TEMPORARY -> {
                    Date.from(now.toInstant().plus(Duration.ofDays(props.temporaryLockDays)))
                }
            }

        accountLockService.lock(
            userId = accusedUserId,
            reason = case.type.verdictReason,
            caseId = case.id,
            until = until,
        )
    }

    /**
     * Takes the convicted messages out of circulation.
     *
     * Only for case types that carry a chat sentence — the same test as
     * [muteFromVerdict], because hiding somebody's words is part of the same
     * judgement about what they said. A sandbagging verdict has no business
     * touching chat.
     *
     * Silencing the author while leaving the abuse up was the outcome of every
     * successful report until this existed.
     */
    private fun hideFromVerdict(case: TribunalCase) {
        if (case.type.chatMuteDays == null) return

        chatModerationService.hideReportedMessages(case.id!!)
    }

    /**
     * Applies [TribunalCaseType.chatMuteDays]. Types with none leave chat alone.
     *
     * Synchronous and in the same transaction as [lockFromVerdict], for the same
     * reason and with the same instant — CHAT_ABUSE has advertised "7-day chat
     * mute" since the case type shipped, and until now nothing carried it out.
     *
     * A mute is not a lock: the muted player keeps playing. Conflating them
     * would either bar every rude player from the board or silence every
     * convicted cheat, and neither is the sentence that was published.
     */
    private fun muteFromVerdict(
        case: TribunalCase,
        accusedUserId: Long,
        now: Date,
    ) {
        val days = case.type.chatMuteDays ?: return

        chatMuteService.mute(
            userId = accusedUserId,
            reason = case.type.verdictReason,
            caseId = case.id,
            until = Date.from(now.toInstant().plus(Duration.ofDays(days))),
        )
    }
}
