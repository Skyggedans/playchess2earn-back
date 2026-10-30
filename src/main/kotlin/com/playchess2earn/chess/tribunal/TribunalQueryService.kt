package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.fairplay.FairPlayQueryService
import com.playchess2earn.chess.fairplay.dto.FairPlayDossierDto
import com.playchess2earn.chess.game.CaseRoundRow
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.money.EarningsQueryService
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.tribunal.dto.AppealStateDto
import com.playchess2earn.chess.tribunal.dto.EligibilityDto
import com.playchess2earn.chess.tribunal.dto.TribunalCaseDto
import com.playchess2earn.chess.tribunal.dto.TribunalArchivePageDto
import com.playchess2earn.chess.tribunal.dto.TribunalCaseGameDto
import com.playchess2earn.chess.tribunal.dto.TribunalModeratorStatusDto
import com.playchess2earn.chess.tribunal.dto.TribunalPanelistDto
import com.playchess2earn.chess.tribunal.dto.TribunalResolvedCaseDto
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import java.sql.Timestamp
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import java.util.Date

/**
 * Read side of the Tribunal. Open cases are anonymized and blind — only the
 * count of sealed votes is exposed, never other reviewers' vote or rationale;
 * the archive reveals the accused and the full panel once resolved.
 */
@Service
class TribunalQueryService(
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val tribunalVoteRepository: TribunalVoteRepository,
    private val moderatorService: TribunalModeratorService,
    private val userRepository: UserRepository,
    private val fairPlayQueryService: FairPlayQueryService,
    private val appealPolicy: TribunalAppealPolicy,
    private val moderatorBondService: ModeratorBondService,
    private val calibrationService: CalibrationService,
    private val props: TribunalProperties,
    private val fairPlayRefundRepository: FairPlayRefundRepository,
    private val gameRepository: GameRepository,
    private val earningsQueryService: EarningsQueryService,
) {
    fun openCases(viewerNickname: String?): List<TribunalCaseDto> {
        val cases = tribunalCaseRepository.findAllByStatusOrderByClosesAtAsc(CaseStatus.OPEN)

        if (cases.isEmpty()) return emptyList()

        val votesByCase =
            tribunalVoteRepository
                .findAllByCaseIdIn(cases.mapNotNull { it.id })
                .groupBy { it.caseId }

        return cases.map { case ->
            val votes = votesByCase[case.id].orEmpty()
            val myVote = viewerNickname?.let { v -> votes.find { it.reviewerNickname == v } }

            TribunalCaseDto(
                id = case.id!!,
                type = case.type,
                title = case.type.title,
                stake = case.stake,
                accusedMasked = mask(case.accusedNickname),
                evidence = case.evidence,
                votesIn = votes.count { it.sealedAt != null },
                votesNeeded = votes.size,
                closesAt = case.closesAt?.time ?: 0L,
                canReview = myVote != null && myVote.sealedAt == null,
                hasVoted = myVote?.sealedAt != null,
                appealOfCaseId = case.appealOfCaseId,
                // The appellant's own account of a live case against them, on a
                // public endpoint: the reviewers hearing it read it, and nobody
                // else does (EG-572). Assigned is enough — one who has voted
                // still sits on the panel.
                statement = case.statement.takeIf { myVote != null },
            )
        }
    }

    /**
     * One page of the public verdict archive, newest first (EG-657).
     *
     * [from] and [to] are epoch millis and both optional; [after] is a cursor
     * this method issued. With none of them it answers what it always did, so
     * a client that predates the window is unaffected — it simply asks for the
     * first page and gets the newest [size] cases.
     *
     * Keyset rather than offset: a case resolved while somebody is reading
     * would shift an offset window under them and serve a row twice (EG-633).
     */
    fun archive(
        from: Long? = null,
        to: Long? = null,
        after: String? = null,
        size: Int = ARCHIVE_PAGE_SIZE,
    ): TribunalArchivePageDto {
        val bounded = size.coerceIn(1, ARCHIVE_MAX_PAGE_SIZE)

        val cursor =
            after?.let {
                ArchiveCursor.decode(it)
                    ?: throw ApiException(HttpStatus.BAD_REQUEST, "Not an archive cursor")
            }

        // One more than asked for: whether anything follows this page is a fact
        // about the next row, and counting the whole table to learn it would
        // undo the point of paging.
        val found =
            tribunalCaseRepository.findArchivePage(
                status = CaseStatus.RESOLVED.name,
                from = from?.let { Timestamp(it) },
                to = to?.let { Timestamp(it) },
                cursorAt = cursor?.let { Timestamp.from(it.resolvedAt) },
                cursorId = cursor?.id,
                limit = bounded + 1,
            )

        val cases = found.take(bounded)

        if (cases.isEmpty()) {
            return TribunalArchivePageDto(items = emptyList(), hasMore = false, nextCursor = null)
        }

        val votesByCase =
            tribunalVoteRepository
                .findAllByCaseIdIn(cases.mapNotNull { it.id })
                .groupBy { it.caseId }
        val rounds = roundsOf(cases)

        val last = cases.last()

        return TribunalArchivePageDto(
            items = cases.map { case -> toResolvedCaseDto(case, votesByCase[case.id].orEmpty(), rounds) },
            hasMore = found.size > bounded,
            nextCursor =
                if (found.size > bounded) {
                    ArchiveCursor(last.resolvedAt!!.toInstant(), last.id!!).encode()
                } else {
                    null
                },
        )
    }

    /**
     * One resolved case, by id. The archive is public, so this is too — it
     * discloses nothing [archive] does not already list. Backs the lockout
     * screen's "What happened" card without shipping the whole archive.
     */
    fun archivedCase(caseId: Long): TribunalResolvedCaseDto {
        val case =
            tribunalCaseRepository
                .findById(caseId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No case with id $caseId") }

        if (case.status != CaseStatus.RESOLVED) {
            throw ApiException(HttpStatus.NOT_FOUND, "Case $caseId is not resolved")
        }

        return toResolvedCaseDto(case, tribunalVoteRepository.findAllByCaseIdIn(listOf(caseId)), roundsOf(listOf(case)))
    }

    /**
     * The rounds [cases] name, by game and number: one query for the whole
     * page, never one per case (EG-576), and none when no case names a round.
     */
    private fun roundsOf(cases: List<TribunalCase>): Map<Pair<String, Int>, CaseRoundRow> {
        val gameIds = cases.filter { it.roundNumber != null }.mapNotNull { it.gameId }.distinct()

        if (gameIds.isEmpty()) return emptyMap()

        return gameRepository.findCaseRounds(gameIds).associateBy { it.gameId to it.roundNumber }
    }

    /**
     * The game [case] is about, as one row of the archive (EG-576): the round
     * it names and whoever sat across from the accused in it. Null for a case
     * with no game or no round, a round not on record, or one the accused did
     * not play.
     */
    private fun gameOf(
        case: TribunalCase,
        rounds: Map<Pair<String, Int>, CaseRoundRow>,
    ): TribunalCaseGameDto? {
        val gameId = case.gameId ?: return null
        val number = case.roundNumber ?: return null
        val round = rounds[gameId to number] ?: return null

        val opponent =
            when (case.accusedNickname) {
                round.whiteNickname -> round.blackNickname
                round.blackNickname -> round.whiteNickname
                else -> null
            } ?: return null

        return TribunalCaseGameDto(
            gameId = gameId,
            roundNumber = number,
            opponentNickname = opponent,
            timeBase = round.timeBase,
            timeIncrement = round.timeIncrement,
            stake = round.stake,
            playedAt = round.playedAt,
        )
    }

    /**
     * Lifted verbatim out of [archive]'s map body so both assemble an identical
     * payload. [archive] keeps its batched `findAllByCaseIdIn` and [roundsOf]
     * (N+1 avoidance across many cases) and passes the pre-grouped votes and
     * rounds in.
     */
    private fun toResolvedCaseDto(
        case: TribunalCase,
        votes: List<TribunalVote>,
        rounds: Map<Pair<String, Int>, CaseRoundRow>,
    ): TribunalResolvedCaseDto {
        val verdict = case.verdict!!

        val panel =
            votes
                .filter { it.sealedAt != null && it.vote != null }
                .map { v ->
                    TribunalPanelistDto(
                        nickname = v.reviewerNickname,
                        accuracyPct = moderatorService.accuracyPct(v.reviewerNickname),
                        vote = v.vote!!,
                        rationale = v.rationale.orEmpty(),
                    )
                }

        return TribunalResolvedCaseDto(
            id = case.id!!,
            type = case.type,
            title = case.type.title,
            accused = case.accusedNickname,
            resolvedAt = case.resolvedAt?.time ?: 0L,
            verdict = verdict,
            penaltySummary = case.penaltySummary.orEmpty(),
            evidence = case.evidence,
            gameId = case.gameId,
            agree = panel.count { agrees(it.vote, verdict) },
            total = panel.size,
            panel = panel,
            appealOfCaseId = case.appealOfCaseId,
            overturnedAt = case.overturnedAt?.time,
            overturnedByCaseId = case.overturnedByCaseId,
            timedOut = case.timedOut,
            game = gameOf(case, rounds),
        )
    }

    /**
     * One case's appeal state, for the person the case is about.
     *
     * 403 to everyone else. The archive is public, but whether somebody appealed
     * — and how their hearing is going — is not: it is a live legal position, and
     * publishing it would let anybody watch a stranger's second chance in real
     * time.
     *
     * Survives the lock being lifted on purpose. Somebody who WON their appeal has
     * no lock left and still has to be able to read the decision, which is exactly
     * why this hangs off the case rather than off the account-lock payload.
     */
    fun appealState(
        caseId: Long,
        viewerNickname: String,
    ): AppealStateDto {
        val case =
            tribunalCaseRepository
                .findById(caseId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No case with id $caseId") }

        if (case.accusedNickname != viewerNickname) {
            throw ApiException(HttpStatus.FORBIDDEN, "This case is not about you")
        }

        val appeal = tribunalCaseRepository.findByAppealOfCaseId(caseId)
        val votes = appeal?.id?.let { tribunalVoteRepository.findAllByCaseId(it) }.orEmpty()
        val blockedBy = appealPolicy.blockReason(case, Date())
        val refund = fairPlayRefundRepository.findByCaseId(caseId)

        return AppealStateDto(
            originalCaseId = caseId,
            canAppeal = blockedBy == null,
            blockedBy = blockedBy,
            appealDeadline = appealPolicy.deadline(case)?.time,
            minStatementChars = props.minStatementChars,
            appealCaseId = appeal?.id,
            appealStatus = appeal?.status,
            appealFiledAt = appeal?.openedAt?.time,
            // Blind, exactly like an open case in the tab: counts only, never who
            // voted or how, until the panel has finished.
            appealVotesIn = appeal?.let { votes.count { v -> v.sealedAt != null } },
            appealVotesNeeded = appeal?.let { votes.size },
            appealClosesAt = appeal?.closesAt?.time,
            appealOutcome = appeal?.verdict,
            overturnedAt = case.overturnedAt?.time,
            statement = appeal?.statement,
            clawedBackAmount = refund?.clawedBackAmount,
            clawbackReturnedAt = refund?.clawbackReturnedAt?.time,
        )
    }

    /**
     * The viewer's most recent appeal, whichever case it was against, or null if
     * they have never filed one.
     *
     * The counterpart to [appealState], which needs a case id the client can only
     * get from a standing lock. An UPHELD appeal lifts that lock — so without this
     * the decision becomes unreadable at the exact moment it takes effect, and the
     * e-mail announcing it would land on a page saying there is nothing to appeal.
     */
    fun myLatestAppeal(viewerNickname: String): AppealStateDto? {
        val appeal =
            tribunalCaseRepository
                .findFirstByAccusedNicknameAndAppealOfCaseIdIsNotNullOrderByOpenedAtDesc(viewerNickname)
                ?: return null

        return appealState(appeal.appealOfCaseId!!, viewerNickname)
    }

    /**
     * The detector's full working for a case's accused.
     *
     * Authorised here rather than only in the URL rules, and more narrowly than
     * the role alone: while a case is open, only the reviewers actually assigned
     * to it may look. That is the same check `castVote` makes, and it stops a
     * moderator who is not on this panel from fishing through another player's
     * measurements. Once a case is resolved the archive is public anyway, so any
     * moderator may read the working behind it.
     *
     * 404 rather than an empty dossier when the player has no reports: "we
     * measured nothing" and "we measured and found nothing" are different
     * answers, and a panel must not confuse them.
     */
    fun dossier(
        caseId: Long,
        viewerNickname: String,
    ): FairPlayDossierDto {
        val case =
            tribunalCaseRepository
                .findById(caseId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No case with id $caseId") }

        if (case.status == CaseStatus.OPEN) {
            if (tribunalVoteRepository.findByCaseIdAndReviewerNickname(caseId, viewerNickname) == null) {
                throw ApiException(HttpStatus.FORBIDDEN, "You are not on this case's panel")
            }
        }

        return fairPlayQueryService.dossier(case.accusedNickname)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No fair-play reports for this account")
    }

    fun openCaseCount(): Int = tribunalCaseRepository.countByStatus(CaseStatus.OPEN).toInt()

    fun moderatorStatus(userId: Long): TribunalModeratorStatusDto {
        val user =
            userRepository
                .findById(userId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No user with id $userId") }

        val isModerator = UserRole.MODERATOR in user.roles
        val snapshot = moderatorService.eligibility(userId)

        return TribunalModeratorStatusDto(
            isModerator = isModerator,
            accuracyPct = if (isModerator) moderatorService.accuracyPct(user.nickname) else null,
            reviewedCount = if (isModerator) moderatorService.reviewedCount(user.nickname) else null,
            earningsThisMonthUsd = if (isModerator) earningsQueryService.moderatorFeesThisMonth(userId) else null,
            eligibility =
                EligibilityDto(
                    reputationHave = snapshot.reputationHave,
                    reputationNeed = snapshot.reputationNeed,
                    gamesHave = snapshot.gamesHave,
                    gamesNeed = snapshot.gamesNeed,
                    accountAgeMonthsHave = snapshot.accountAgeMonthsHave,
                    accountAgeMonthsNeed = snapshot.accountAgeMonthsNeed,
                    calibrationPassed = snapshot.calibrationPassed,
                    calibrationScore = snapshot.calibrationScore,
                    calibrationPassMark = snapshot.calibrationPassMark,
                    calibrationQuestions = snapshot.calibrationQuestions,
                    bondHeldUsd = snapshot.bondHeldUsd,
                    bondRequiredUsd = snapshot.bondRequiredUsd,
                    meetsBaseline = snapshot.meetsBaseline,
                    meetsAll = snapshot.meetsAll,
                ),
            bond = moderatorBondService.state(userId),
            calibration = calibrationService.state(userId),
        )
    }

    private fun agrees(
        vote: VoteChoice,
        verdict: Verdict,
    ): Boolean =
        (vote == VoteChoice.GUILTY && verdict == Verdict.GUILTY) ||
            (vote == VoteChoice.NOT_GUILTY && verdict == Verdict.NOT_GUILTY)

    /** `kingslayer_x` -> `k*****r_x`. Short nicknames are returned unchanged. */
    private fun mask(nickname: String): String =
        if (nickname.length <= 3) {
            nickname
        } else {
            "${nickname.first()}*****${nickname.takeLast(2)}"
        }

    companion object {
        /** What a client that names no page size gets. */
        const val ARCHIVE_PAGE_SIZE = 20

        /**
         * The ceiling on one, so a caller cannot ask for the whole table back
         * by naming a large enough number — which is the thing this ticket
         * exists to stop.
         */
        const val ARCHIVE_MAX_PAGE_SIZE = 100
    }
}
