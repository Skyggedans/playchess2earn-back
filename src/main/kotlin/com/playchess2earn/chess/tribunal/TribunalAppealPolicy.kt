package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.tribunal.dto.AppealBlockReason
import org.springframework.stereotype.Component
import java.util.Date

/**
 * Who may appeal what, and until when.
 *
 * Its own component rather than a method on either service, because both sides
 * need the same answer: the read side decides whether the screen offers the
 * button, and the write side decides whether to honour the request. Split across
 * the two they would drift, and the failure mode is an enabled button that 409s.
 */
@Component
class TribunalAppealPolicy(
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val props: TribunalProperties,
) {
    /**
     * Why [case] cannot be appealed **by the person it is about**, or null when it
     * can.
     *
     * Says nothing about who is asking — the caller checks that first, and
     * deliberately before this, so a stranger cannot learn a case's state from
     * which refusal comes back.
     */
    fun blockReason(
        case: TribunalCase,
        now: Date,
    ): AppealBlockReason? =
        when {
            case.appealOfCaseId != null -> AppealBlockReason.IS_AN_APPEAL
            case.status != CaseStatus.RESOLVED -> AppealBlockReason.NOT_RESOLVED
            case.verdict != Verdict.GUILTY -> AppealBlockReason.NOT_GUILTY_VERDICT
            tribunalCaseRepository.existsByAppealOfCaseId(case.id!!) -> AppealBlockReason.ALREADY_APPEALED
            deadline(case)?.before(now) == true -> AppealBlockReason.WINDOW_CLOSED
            else -> null
        }

    /**
     * The last instant [case] can be appealed, or null when it was never decided.
     *
     * [TribunalProperties.appealGraceUntil] is a one-off amnesty. Without it, the
     * day appeals ship not one already-decided case is appealable — including
     * every permanent lock currently in force, whose only documented way out has
     * always been "a successful appeal". Set it to the deploy instant, clear it
     * once the backlog has drained.
     */
    fun deadline(case: TribunalCase): Date? {
        val resolvedAt = case.resolvedAt ?: return null
        val ordinary = Date.from(resolvedAt.toInstant().plus(props.appealWindow))
        val grace = props.appealGraceUntil ?: return ordinary

        return maxOf(ordinary, Date.from(grace.plus(props.appealWindow)))
    }
}
