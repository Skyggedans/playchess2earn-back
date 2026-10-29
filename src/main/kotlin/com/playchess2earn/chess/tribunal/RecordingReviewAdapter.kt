package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.livekit.RecordingReviewPort
import org.springframework.stereotype.Component
import java.util.Date

/**
 * Tells the recording side who may watch a game's video and which videos a
 * case still needs (EG-639).
 *
 * **Who may watch** is the panel, not the role. Being a moderator is
 * self-serve — reputation, a calibration test, a bond — and a recording may
 * show a player's screen, so it opens only to a reviewer holding a
 * [TribunalVote] slot on an OPEN case about that game whose round is the one
 * asked for, or none (a whole-game case, or one opened before cases named
 * their round). An appeal is a case with a fresh panel that carries its
 * original's game and round, so its reviewers watch the same video. Unlike the
 * dossier, a resolved case opens nothing: once the panel has decided, nobody on
 * it needs the footage. Administrators are let in by the caller, not here.
 *
 * **What is kept** past the retention window is what a case could still need:
 * a case that is OPEN, ESCALATED to staff, or RESOLVED and still appealable
 * by [TribunalAppealPolicy] — the same answer the appeal button reads, so the
 * video lasts exactly as long as the button does. An appeal row is never
 * appealable itself, so once it resolves it holds nothing, and neither does
 * the original it consumed.
 *
 * A case with no game — chat abuse, a collusion finding not tied to one —
 * matches no recording and holds none.
 *
 * Here, in an adapter owned by `tribunal`, rather than as a second bean: the
 * recording side injects ONE [RecordingReviewPort].
 */
@Component
class RecordingReviewAdapter(
    private val cases: TribunalCaseRepository,
    private val votes: TribunalVoteRepository,
    private val appealPolicy: TribunalAppealPolicy,
) : RecordingReviewPort {
    override fun sitsOnOpenPanel(
        nickname: String,
        gameId: String,
        roundNumber: Int,
    ): Boolean =
        cases
            .findAllByGameIdAndStatus(gameId, CaseStatus.OPEN)
            .filter { it.roundNumber == null || it.roundNumber == roundNumber }
            .any { votes.findByCaseIdAndReviewerNickname(it.id!!, nickname) != null }

    override fun heldGameIds(
        gameIds: Collection<String>,
        now: Date,
    ): Set<String> {
        if (gameIds.isEmpty()) return emptySet()

        return cases
            .findAllByGameIdIn(gameIds)
            .filter { holds(it, now) }
            .mapNotNull { it.gameId }
            .toSet()
    }

    private fun holds(
        case: TribunalCase,
        now: Date,
    ): Boolean =
        when (case.status) {
            CaseStatus.OPEN, CaseStatus.ESCALATED -> true
            CaseStatus.RESOLVED -> appealPolicy.blockReason(case, now) == null
        }
}
