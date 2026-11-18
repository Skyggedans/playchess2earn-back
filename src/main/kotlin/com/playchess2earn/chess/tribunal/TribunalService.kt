package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.chat.ChatModerationService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.RoundAnnulmentService
import com.playchess2earn.chess.money.FairPlayRefund
import com.playchess2earn.chess.reputation.AccountLockService
import com.playchess2earn.chess.reputation.ChatMuteService
import com.playchess2earn.chess.reputation.ReputationService
import com.playchess2earn.chess.reputation.ReputationSource
import com.playchess2earn.chess.shared.event.FairPlayVerdictOverturnedEvent
import com.playchess2earn.chess.shared.event.TribunalAppealDecidedEvent
import com.playchess2earn.chess.shared.event.TribunalCaseOpenedEvent
import com.playchess2earn.chess.shared.event.TribunalVerdictEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.tribunal.dto.AppealBlockReason
import com.playchess2earn.chess.user.AccountLockKind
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
    private val appealPolicy: TribunalAppealPolicy,
    private val fairPlayRefundService: FairPlayRefundService,
    private val moderatorFeeService: ModeratorFeeService,
    private val roundAnnulmentService: RoundAnnulmentService,
    private val props: TribunalProperties,
) {
    /**
     * Open a case from a player report. Free-text reports map to CHAT_ABUSE (the
     * clean follow-up is a reported `type` on the complaint). Deduped: one open
     * report-case per accused at a time — returns null when one already stands.
     */
    @IgnorableReturnValue
    @Transactional
    fun openCaseFromComplaint(
        complaintId: Long,
        gameId: String,
        roundNumber: Int?,
        accusedNickname: String,
        reporterNickname: String,
        reason: String,
    ): TribunalCase? {
        val hasOpenCase =
            tribunalCaseRepository.existsByAccusedNicknameAndTypeAndStatusAndAppealOfCaseIdIsNull(
                accusedNickname,
                TribunalCaseType.CHAT_ABUSE,
                CaseStatus.OPEN,
            )

        if (hasOpenCase) return null

        return openCase(
            type = TribunalCaseType.CHAT_ABUSE,
            gameId = gameId,
            roundNumber = roundNumber,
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
            tribunalCaseRepository.existsByAccusedNicknameAndTypeAndStatusAndAppealOfCaseIdIsNull(
                accusedNickname,
                TribunalCaseType.CHAT_ABUSE,
                CaseStatus.OPEN,
            )

        if (hasOpenCase) return null

        return openCase(
            type = TribunalCaseType.CHAT_ABUSE,
            gameId = null,
            roundNumber = null,
            complaintId = null,
            accusedNickname = accusedNickname,
            reporterNickname = reporterNickname,
            evidence = evidence,
            stake = null,
        )
    }

    @IgnorableReturnValue
    @Transactional
    fun openEngineAssistanceCase(
        gameId: String?,
        roundNumber: Int?,
        accusedNickname: String,
        evidence: String,
        stake: BigDecimal?,
    ): TribunalCase =
        openCase(
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            gameId = gameId,
            roundNumber = roundNumber,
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
        roundNumber: Int?,
        accusedNickname: String,
        evidence: String,
        findingId: Long?,
    ): TribunalCase =
        openCase(
            type = type,
            gameId = gameId,
            roundNumber = roundNumber,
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
        roundNumber: Int?,
        complaintId: Long?,
        accusedNickname: String,
        reporterNickname: String?,
        evidence: String?,
        stake: BigDecimal?,
        findingId: Long? = null,
        appealOfCaseId: Long? = null,
        statement: String? = null,
        excludeReviewers: Set<String> = emptySet(),
        minimumPanel: Int? = null,
    ): TribunalCase {
        val now = Date()

        // Drawn BEFORE anything is written, so a panel that cannot be seated
        // refuses without leaving a case behind. Ordinary intake does not care —
        // it passes no [minimumPanel] and keeps today's behaviour — but an appeal
        // must not burn its one shot on a hearing that can never reach a verdict.
        val reviewers = assignReviewers(accusedNickname, excludeReviewers)

        if (minimumPanel != null && reviewers.size < minimumPanel) {
            throw CodedApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                ApiErrorCode.APPEAL_NO_REVIEWERS,
                "Not enough independent reviewers are available right now — please try again later",
            )
        }

        val case =
            tribunalCaseRepository.save(
                TribunalCase(
                    gameId = gameId,
                    roundNumber = roundNumber,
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
                    appealOfCaseId = appealOfCaseId,
                    statement = statement,
                ),
            )

        reviewers.forEach { nickname ->
            tribunalVoteRepository.save(TribunalVote(caseId = case.id!!, reviewerNickname = nickname))
        }

        val reviewerUserIds = reviewers.mapNotNull { userRepository.findByNickname(it)?.id }
        eventPublisher.publishEvent(TribunalCaseOpenedEvent(case.id!!, reviewerUserIds))

        return case
    }

    /**
     * Draws a panel: eligible moderators, minus the accused, minus anyone they
     * have faced recently, minus [exclude].
     *
     * [exclude] is how an appeal gets a genuinely fresh panel. It carries every
     * reviewer ASSIGNED to the original case, not merely those who sealed a vote:
     * a reviewer who sat the first hearing out has still read it, and the promise
     * made to the appellant in writing is "nobody from the original panel".
     */
    private fun assignReviewers(
        accusedNickname: String,
        exclude: Set<String> = emptySet(),
    ): List<String> {
        val since = Date.from(Instant.now().minus(props.opponentExclusionWindow))

        val recentOpponents =
            gameRepository
                .findOpponentNicknamesSince(accusedNickname, since)
                .filterNotNull()
                .toSet()

        return moderatorService
            .moderatorNicknames()
            .filter { it != accusedNickname && it !in recentOpponents && it !in exclude }
            .shuffled()
            .take(props.panelSize)
    }

    /**
     * Files the one appeal a case gets, as a second [TribunalCase] pointing at the
     * first.
     *
     * An appeal is the same object as the thing it appeals — an accusation put to
     * five reviewers who vote blind — so it reuses this entity, the panel draw,
     * the sealing rules, [castVote] and the public archive rather than growing a
     * parallel set of all of them.
     *
     * The 403 comes BEFORE the state guards on purpose: a stranger must not be
     * able to learn whether a case is resolved, guilty or already appealed by
     * reading which refusal they get.
     *
     * "One appeal per case" is promised to the appellant in writing. It is
     * guaranteed by `uq_tribunal_cases_appeal_of`, not by the check here — two
     * submissions racing would both pass this one.
     */
    @IgnorableReturnValue
    @Transactional
    fun openAppeal(
        caseId: Long,
        appellantNickname: String,
        statement: String,
    ): TribunalCase {
        val case =
            tribunalCaseRepository
                .findById(caseId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No case with id $caseId") }

        if (case.accusedNickname != appellantNickname) {
            throw ApiException(HttpStatus.FORBIDDEN, "This case is not about you")
        }

        when (appealPolicy.blockReason(case, Date())) {
            AppealBlockReason.IS_AN_APPEAL ->
                throw ApiException(HttpStatus.CONFLICT, "An appeal cannot itself be appealed")

            AppealBlockReason.NOT_RESOLVED ->
                throw ApiException(HttpStatus.CONFLICT, "This case has not been decided yet")

            AppealBlockReason.NOT_GUILTY_VERDICT ->
                throw ApiException(HttpStatus.CONFLICT, "This case was dismissed — there is nothing to appeal")

            AppealBlockReason.ALREADY_APPEALED ->
                throw ApiException(HttpStatus.CONFLICT, "This case has already had its one appeal")

            AppealBlockReason.WINDOW_CLOSED ->
                throw ApiException(HttpStatus.CONFLICT, "The window for appealing this case has closed")

            AppealBlockReason.NOT_THE_ACCUSED -> throw ApiException(HttpStatus.FORBIDDEN, "This case is not about you")

            null -> Unit
        }

        val trimmed = statement.trim()

        // Enforced here as well as by the request annotations: the service is
        // called directly by its tests, with no web layer to validate anything.
        if (trimmed.length < props.minStatementChars) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "An appeal statement of at least ${props.minStatementChars} characters is required",
            )
        }

        val originalPanel =
            tribunalVoteRepository
                .findAllByCaseId(caseId)
                .map { it.reviewerNickname }
                .toSet()

        return openCase(
            type = case.type,
            gameId = case.gameId,
            roundNumber = case.roundNumber,
            complaintId = case.complaintId,
            accusedNickname = case.accusedNickname,
            reporterNickname = case.reporterNickname,
            evidence = case.evidence,
            stake = case.stake,
            findingId = case.findingId,
            appealOfCaseId = caseId,
            statement = trimmed,
            excludeReviewers = originalPanel,
            minimumPanel = props.verdictThreshold,
        )
    }

    @Transactional
    fun castVote(
        voterNickname: String,
        caseId: Long,
        choice: VoteChoice,
        rationale: String,
    ) {
        // Under the case's row lock, before anything is counted: of a vote and
        // the sweep, or of the last two votes, the second waits here for the
        // first to commit, then counts what it wrote (EG-531).
        val case =
            tribunalCaseRepository.findByIdForUpdate(caseId)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No case with id $caseId")

        if (case.status != CaseStatus.OPEN) {
            throw ApiException(HttpStatus.CONFLICT, "This case is not open for voting")
        }

        // Its term is up: the sweep decides it, and a vote now would race the
        // sweep's verdict with one of its own (EG-531, owner decision 1).
        if (case.closesAt?.let { !Date().before(it) } == true) {
            throw ApiException(HttpStatus.CONFLICT, "Voting on this case has closed")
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

    /**
     * Dispatches on what kind of case this is. An appeal is scored, sentenced and
     * announced by different rules, and folding both into one body is how an
     * appeal ends up applying the penalty a second time.
     */
    private fun resolve(
        case: TribunalCase,
        votes: List<TribunalVote>,
        timedOut: Boolean = false,
    ) {
        if (case.appealOfCaseId != null) {
            resolveAppeal(case, votes, timedOut)
        } else {
            resolveOriginal(case, votes, timedOut)
        }
    }

    /**
     * The one place a tally becomes a verdict, shared by the vote path and the
     * sweeper so the two can never disagree.
     *
     * | | guilty >= T | notGuilty >= T | neither |
     * |---|---|---|---|
     * | all sealed | GUILTY | NOT_GUILTY | null -> ESCALATED |
     * | timed out | GUILTY | NOT_GUILTY | **NOT_GUILTY** |
     *
     * A case that runs out of time without the panel carrying the accusation
     * falls apart, exactly as it would in front of any other tribunal: the burden
     * is on the accusation, and reviewers not turning up is not evidence.
     *
     * Appeals never come through here — see [resolveAppeal], which has no `null`
     * branch at all.
     */
    private fun verdictFor(
        guilty: Int,
        notGuilty: Int,
        timedOut: Boolean,
    ): Verdict? =
        when {
            guilty >= props.verdictThreshold -> Verdict.GUILTY
            notGuilty >= props.verdictThreshold -> Verdict.NOT_GUILTY
            timedOut -> Verdict.NOT_GUILTY
            else -> null
        }

    /**
     * Ids of cases nobody is going to finish: past their term, plus escalations
     * that have waited out [TribunalProperties.escalationGrace].
     *
     * Read-only and outside a transaction — the sweeper re-reads each case inside
     * its own before touching it.
     */
    fun timedOutCaseIds(now: Date = Date()): List<Long> =
        tribunalCaseRepository.findIdsByStatusAndClosesAtBefore(CaseStatus.OPEN, now) +
            tribunalCaseRepository.findIdsByStatusAndResolvedAtBefore(
                CaseStatus.ESCALATED,
                Date(now.time - props.escalationGrace.toMillis()),
            )

    /**
     * Closes one case whose clock has run out. Returns false when there was
     * nothing to do.
     *
     * The re-read inside this transaction, under the case's row lock, is the
     * whole safety story: between the scan and here, the fifth reviewer may
     * have sealed their vote and resolved the case the ordinary way, or be
     * doing so right now. The lock makes this wait for that vote to commit
     * (EG-531); then the status no longer matches and this backs out, rather
     * than stamping a second verdict over a real one.
     */
    @Transactional
    fun resolveOnTimeout(caseId: Long): Boolean {
        val case = tribunalCaseRepository.findByIdForUpdate(caseId) ?: return false

        if (case.status != CaseStatus.OPEN && case.status != CaseStatus.ESCALATED) return false

        resolve(case, tribunalVoteRepository.findAllByCaseId(caseId), timedOut = true)

        return true
    }

    /**
     * Decides an appeal, and never punishes anybody.
     *
     * Three differences from [resolveOriginal], all deliberate:
     *
     * 1. **No penalty, ever.** The appellant has already been sentenced by the
     *    case being appealed. Applying [TribunalCaseType.penaltyDelta] again — or
     *    locking, muting or hiding again — would mean losing an appeal costs a
     *    second conviction. This is the load-bearing invariant of the whole
     *    feature and has a test of its own.
     * 2. **Never escalates.** "Fewer than [TribunalProperties.verdictThreshold]
     *    votes to overturn" and "the panel split" are the same answer to the only
     *    question being asked, so there is no `null` branch to fall into. The
     *    appellant is told the verdict stands rather than left in a status with no
     *    exit.
     * 3. **Its own event.** See [TribunalAppealDecidedEvent].
     */
    private fun resolveAppeal(
        case: TribunalCase,
        votes: List<TribunalVote>,
        timedOut: Boolean,
    ) {
        val notGuilty = votes.count { it.vote == VoteChoice.NOT_GUILTY }
        val overturned = notGuilty >= props.verdictThreshold
        val now = Date()

        tribunalCaseRepository.save(
            case.copy(
                status = CaseStatus.RESOLVED,
                verdict = if (overturned) Verdict.NOT_GUILTY else Verdict.GUILTY,
                penaltySummary = if (overturned) "Original verdict overturned" else "Original verdict stands",
                resolvedAt = now,
                timedOut = timedOut,
            ),
        )

        val accusedUserId = userRepository.findByNickname(case.accusedNickname)?.id

        if (overturned) {
            undoVerdict(case, accusedUserId, now)
        }

        if (accusedUserId != null) {
            eventPublisher.publishEvent(
                TribunalAppealDecidedEvent(
                    appealCaseId = case.id!!,
                    originalCaseId = case.appealOfCaseId!!,
                    accusedUserId = accusedUserId,
                    overturned = overturned,
                ),
            )
        }
    }

    /**
     * Puts back everything the original verdict took, and says so in public.
     *
     * Note the deliberate asymmetry with sentencing. `AccountLockService.lock` and
     * `ChatMuteService.mute` swallow every failure, because a sanction that fails
     * must not cost the platform a verdict. Lifting is the mirror image: an
     * overturn recorded in the public archive while the account stays locked is
     * the worst outcome this flow has, so [AccountLockService.lift] propagates and
     * takes the whole overturn down with it. Only `unhideMessages` stays
     * best-effort — a message still hidden is untidy, a player still locked is a
     * broken promise.
     */
    private fun undoVerdict(
        appeal: TribunalCase,
        accusedUserId: Long?,
        now: Date,
    ) {
        val originalCaseId = appeal.appealOfCaseId!!
        val original = tribunalCaseRepository.findById(originalCaseId).orElse(null) ?: return
        val reason = "Overturned on appeal (case #${appeal.id})"

        accountLockService.lift(caseId = originalCaseId, reason = reason)
        chatMuteService.lift(caseId = originalCaseId, reason = reason)
        chatModerationService.unhideMessages(originalCaseId)

        if (accusedUserId != null) {
            // The exact inverse of what the verdict applied. `applyEvent` clamps
            // the score to 0..100, so a reversal is not always arithmetically
            // exact — it cannot restore points above the ceiling the score has
            // since climbed to. SYSTEM rather than TRIBUNAL because no panel
            // judged the player here; this is the platform correcting itself, and
            // ReputationSource.SYSTEM already documents "correction" as its use.
            reputationService.applyEvent(
                userId = accusedUserId,
                delta = -original.type.penaltyDelta,
                reason = "Tribunal verdict overturned on appeal",
                source = ReputationSource.SYSTEM,
                caseId = appeal.id,
            )
        }

        // What the verdict clawed back goes back to the accused, and the victim
        // keeps their refund (EG-571). After the reputation correction: the
        // accused's users row, then their balance, as a settlement takes them.
        val refund = fairPlayRefundService.returnClawback(originalCaseId, now)

        // The fine goes back with it. The panel keeps its fees: they read the
        // evidence and voted, and the platform carries its own mistake — the
        // decision EG-571 recorded for the clawback (EG-667).
        if (refund != null) moderatorFeeService.returnFine(refund, now)

        // The archive is where the verdict was published, so it is where the
        // correction has to appear. Leaving it out would let the original stand
        // for every reader but the appellant.
        tribunalCaseRepository.save(
            original.copy(overturnedAt = now, overturnedByCaseId = appeal.id),
        )

        // The round the overturned verdict took out counts again (EG-445) —
        // unless another verdict still standing took it out too, which puts
        // its own mark back.
        roundAnnulmentService.restoreAnnulledBy(originalCaseId).forEach { round ->
            tribunalCaseRepository
                .findStandingVerdictsOnRound(round.gameId, round.number)
                .firstOrNull { it.id != originalCaseId && it.type.annulsWonRound }
                ?.let(::annulWonRound)
        }

        tellTheOpponent(original, refund)
    }

    /**
     * Tells the player on the other side of [original]'s game that its verdict
     * was overturned (EG-571): the one its [refund] paid, who keeps it, or —
     * when it paid nobody — the other player on the round the case names. A
     * case nobody played against, or whose round is not on record, tells
     * nobody.
     */
    private fun tellTheOpponent(
        original: TribunalCase,
        refund: FairPlayRefund?,
    ) {
        val opponentUserId = refund?.victim?.id ?: opponentOnRound(original) ?: return

        eventPublisher.publishEvent(
            FairPlayVerdictOverturnedEvent(
                caseId = original.id!!,
                opponentUserId = opponentUserId,
                refundUsd = refund?.refundedAmount,
            ),
        )
    }

    /** Whoever sat across from the accused on the round a fair-play [case] names, or null. */
    private fun opponentOnRound(case: TribunalCase): Long? {
        if (!case.type.refundsVictim) return null

        val gameId = case.gameId ?: return null
        val round = case.roundNumber ?: return null
        val parties = gameRepository.findSettledRound(gameId, round, GameStatus.FINISHED) ?: return null

        val opponent =
            when (case.accusedNickname) {
                parties.whiteNickname -> parties.blackNickname
                parties.blackNickname -> parties.whiteNickname
                else -> null
            } ?: return null

        return userRepository.findByNickname(opponent)?.id
    }

    /** Takes [case]'s round out of the score when its type says so and it names one (EG-445). */
    private fun annulWonRound(case: TribunalCase) {
        if (!case.type.annulsWonRound) return

        val gameId = case.gameId ?: return
        val round = case.roundNumber ?: return

        roundAnnulmentService.annulWonBy(case.id!!, gameId, round, case.accusedNickname)
    }

    private fun resolveOriginal(
        case: TribunalCase,
        votes: List<TribunalVote>,
        timedOut: Boolean,
    ) {
        val guilty = votes.count { it.vote == VoteChoice.GUILTY }
        val notGuilty = votes.count { it.vote == VoteChoice.NOT_GUILTY }
        val verdict = verdictFor(guilty, notGuilty, timedOut)
        val now = Date()

        if (verdict == null) {
            tribunalCaseRepository.save(case.copy(status = CaseStatus.ESCALATED, resolvedAt = now))

            return
        }

        val accused = userRepository.findByNickname(case.accusedNickname)
        val accusedUserId = accused?.id

        // Before the sentence writes anybody's row: the accused's and the
        // victim's users rows, lowest id first, as a game's settlement takes
        // them. The sentence writes the accused's row (the penalty), both
        // balances (the refund), then the victim's ratings; a settlement of the
        // same two players locks both users rows first and moves the money
        // after, so with money enforced each held what the other wanted next
        // (EG-531, from EG-508).
        if (verdict == Verdict.GUILTY && accused != null) fairPlayRefundService.lockParties(case, accused)

        tribunalCaseRepository.save(
            case.copy(
                status = CaseStatus.RESOLVED,
                verdict = verdict,
                penaltySummary = if (verdict == Verdict.GUILTY) case.type.penaltySummary else "Case dismissed",
                resolvedAt = now,
                timedOut = timedOut,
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
            // The other half of the sentence. Punishing the cheat and leaving the
            // person they beat out of pocket was the outcome of every guilty
            // engine verdict until this call existed.
            val refund = fairPlayRefundService.refundFromVerdict(case, accusedUserId, now)

            // And the panel's share of the fine, out of whatever is left on the
            // convicted account once the victim has been repaid in full
            // (EG-667). After the refund, never before it: the promise to the
            // person who was cheated outranks the promise to the reviewers.
            if (refund != null) moderatorFeeService.payPanel(refund, votes, verdict)
        }

        // A round the cheat won counts for nobody (EG-445) — whether or not the
        // accused still has an account to sentence. Last: it holds the game's
        // row until the verdict commits (EG-549), and takes it after the
        // players' rows the refund locked, in the order a game's settlement does.
        if (verdict == Verdict.GUILTY) annulWonRound(case)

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

        // A verdict is a fair-play sanction, not a finding of fraud: the player
        // keeps their wallet history and may withdraw what is left. Closing the
        // wallet is an admin's BAN, decided case by case (EG-782).
        accountLockService.lock(
            userId = accusedUserId,
            reason = case.type.verdictReason,
            caseId = case.id,
            until = until,
            kind = AccountLockKind.FREEZE,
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
