package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.FairPlayRefund
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Date

/**
 * The fine a confirmed case charges, and the reviewers it pays (EG-667).
 *
 * The moderator screen has told candidates in writing since it shipped that
 * "Moderators earn a share of confirmed-case fines", and the mockup prints the
 * figure on a moderator's own card. There was no fine and no pool: a guilty
 * verdict clawed back exactly what it paid the victim — often less, the
 * platform covering the rest — and the five people who read the evidence were
 * paid nothing at all.
 *
 * The owner's rule (2026-10-30) is two sentences, and every decision below
 * follows from them: the fine rides **on top of** the clawback, so the victim is
 * made whole first and the panel is paid out of what is still there; and only
 * the reviewers whose sealed vote matched the verdict are paid, the same rule
 * reviewer accuracy is already scored on ([agreesWith]).
 *
 * What the house takes from this: nothing. The fine charged is exactly the sum
 * credited to the panel — the cents that will not divide between them are never
 * taken off the convicted account in the first place, because a "fine pool" the
 * platform skims is a different product from the one the screen describes.
 *
 * Called inside the verdict's own transaction, straight after
 * [FairPlayRefundService.refundFromVerdict]: the refund's UNIQUE `case_id` is
 * what makes a verdict impossible to pay out twice, and EG-531 serialises
 * resolution on a case row lock above that, so this needs no claim of its own.
 */
@Service
class ModeratorFeeService(
    private val moneyService: MoneyService,
    private val userRepository: UserRepository,
    private val fairPlayRefundRepository: FairPlayRefundRepository,
    private val props: TribunalModeratorProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Fines the account [refund] convicted and splits the fine between the
     * reviewers who called it. Returns what was actually collected — zero
     * whenever nothing was, which is a normal outcome and not a failure.
     *
     * Order matters twice over. The panel is resolved first, because a fine
     * with no payee is the platform charging a player for its own benefit; and
     * the charge is [MoneyService.debitUpTo] rather than a debit, because by
     * the time a panel decides the money may have been staked, lost or
     * withdrawn — and the victim's refund has already taken whatever was there.
     */
    @IgnorableReturnValue
    fun payPanel(
        refund: FairPlayRefund,
        votes: List<TribunalVote>,
        verdict: Verdict,
    ): BigDecimal {
        val panel = panelThatCalledIt(votes, verdict)

        if (panel.isEmpty()) return BigDecimal.ZERO

        val seats = panel.size.toBigDecimal()
        val share = fineOn(refund.stakeAmount).divide(seats, 2, RoundingMode.DOWN)

        if (share <= BigDecimal.ZERO) return BigDecimal.ZERO

        val offender = userRepository.findById(refund.offenderUserId).orElse(null) ?: return BigDecimal.ZERO
        val reference = refund.caseId.toString()

        val collected =
            moneyService.debitUpTo(
                user = offender,
                amount = share.multiply(seats),
                type = BalanceTxType.FAIRPLAY_FINE,
                referenceType = MoneyService.REF_TRIBUNAL_CASE,
                referenceId = reference,
            )

        if (collected <= BigDecimal.ZERO) return BigDecimal.ZERO

        // Re-split what was actually there. A balance that covered less than
        // the fine leaves at most a few cents undistributed, which the ledger
        // keeps as the house's — the alternative is a second trip to the
        // database to take cents off an account that has just been emptied.
        val paid = collected.divide(seats, 2, RoundingMode.DOWN)

        if (paid > BigDecimal.ZERO) {
            panel.forEach { reviewer ->
                moneyService.credit(
                    user = reviewer,
                    amount = paid,
                    type = BalanceTxType.MODERATOR_FEE,
                    referenceType = MoneyService.REF_TRIBUNAL_CASE,
                    referenceId = reference,
                )
            }
        }

        fairPlayRefundRepository.recordFineCollected(refund.caseId, collected)

        log.info(
            "Tribunal case {} fined {} {} for the panel: {} each to {}",
            refund.caseId,
            offender.nickname,
            collected,
            paid,
            panel.map { it.nickname },
        )

        return collected
    }

    /**
     * Gives [refund]'s fine back to the account it was charged to, an appeal
     * having overturned the verdict. Returns what went back, zero when nothing
     * did.
     *
     * The panel keeps its pay: the reviewers read the evidence and voted, and
     * the platform carries its own mistake — the decision EG-571 recorded for
     * the clawback, which this follows rather than reopens.
     *
     * Once. The stamp is a conditional update the database decides
     * ([FairPlayRefundRepository.markFineReturned]), so a retried or replayed
     * overturn finds it taken and credits nothing.
     */
    @IgnorableReturnValue
    fun returnFine(
        refund: FairPlayRefund,
        now: Date,
    ): BigDecimal {
        if (refund.fineCollectedAmount <= BigDecimal.ZERO || refund.fineReturnedAt != null) return BigDecimal.ZERO

        val offender = userRepository.findById(refund.offenderUserId).orElse(null) ?: return BigDecimal.ZERO

        if (fairPlayRefundRepository.markFineReturned(refund.caseId, now) == 0) return BigDecimal.ZERO

        moneyService.credit(
            user = offender,
            amount = refund.fineCollectedAmount,
            type = BalanceTxType.FAIRPLAY_FINE_RETURN,
            referenceType = MoneyService.REF_TRIBUNAL_CASE,
            referenceId = refund.caseId.toString(),
        )

        log.info(
            "Tribunal case {} overturned: the {} fine goes back to {}, the panel's fees stay paid",
            refund.caseId,
            refund.fineCollectedAmount,
            offender.nickname,
        )

        return refund.fineCollectedAmount
    }

    /**
     * The reviewers to pay: a sealed vote that agreed with the verdict, under a
     * name that still answers to an account.
     *
     * Names that belong to nobody are skipped rather than treated as an error.
     * Cases from before the reviewer pool was real carry them, the e2e seed
     * writes four of them on purpose, and a moderator may close their account
     * between voting and the verdict — none of which should stop the people who
     * are still here from being paid.
     */
    private fun panelThatCalledIt(
        votes: List<TribunalVote>,
        verdict: Verdict,
    ): List<User> =
        votes
            .filter { it.sealedAt != null && it.vote.agreesWith(verdict) }
            .mapNotNull { userRepository.findByNickname(it.reviewerNickname) }

    /** [props]'s share of the stake the convicted account took, in whole cents. */
    private fun fineOn(stake: BigDecimal): BigDecimal =
        stake
            .multiply(props.finePct.toBigDecimal())
            .divide(BigDecimal(100), 2, RoundingMode.DOWN)
}
