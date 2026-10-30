package com.playchess2earn.chess.tribunal


/** A reviewer's sealed vote. ABSTAIN (conflict of interest) does not count
 *  toward either side of the verdict tally. */
enum class VoteChoice { GUILTY, NOT_GUILTY, ABSTAIN }

/**
 * Whether this vote called the case the way [verdict] did.
 *
 * ABSTAIN agrees with nothing: a reviewer who stood aside for a conflict of
 * interest is neither scored on it ([TribunalModeratorService.accuracyPct]) nor
 * paid for it ([ModeratorFeeService.payPanel]). One rule in one place — the two
 * reading it differently is a drift nobody would notice until a moderator
 * compared their accuracy with their pay.
 */
fun VoteChoice?.agreesWith(verdict: Verdict?): Boolean =
    (this == VoteChoice.GUILTY && verdict == Verdict.GUILTY) ||
        (this == VoteChoice.NOT_GUILTY && verdict == Verdict.NOT_GUILTY)
