package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.collusion.CollusionHoldService
import com.playchess2earn.chess.crypto.PayoutHoldPort
import com.playchess2earn.chess.fairplay.FairPlayRiskService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Component

/**
 * Holds a payout while a fair-play question about the account is unresolved.
 *
 * Three reasons, each with a different owner and therefore a different switch.
 *
 * An **open engine-assistance case** is the obvious one: money should not leave
 * while a panel is deciding whether it was won honestly. It lifts by itself the
 * moment the case resolves, either way. A case only exists because a human or a
 * deliberately-enabled detector put it there, so it is not gated on the detector
 * still running — only on the master switch.
 *
 * The **pre-emptive fair-play hold** closes the gap the first cannot. The
 * detector wakes on a schedule, so between a suspicious game and a case being
 * opened there is a window in which the winnings can simply be withdrawn. So a
 * payout also waits while the account's current aggregate is at or above
 * `holdRisk` — one step below the threshold that opens a case.
 *
 * An **open collusion finding** naming the account, or naming another member of
 * its link cluster. That second clause is the point of having a cluster: money
 * leaving through a linked account is the same money.
 *
 * None is a punishment: nothing is rejected, no balance is frozen, and the
 * request simply waits for a human instead of approving itself.
 *
 * ## Why the second reason is gated on `autodetect.enabled`
 *
 * It used to not be, and that was a real hole. Shadow mode — the documented
 * first stage of rolling this out — is `ANALYSIS_ENABLED=true` with
 * `TRIBUNAL_AUTODETECT_ENABLED=false`, and it promises that reports accumulate
 * while nobody is acted upon. But this hold reads `FairPlayRiskService`
 * directly, which only ever consulted `fairplay.enabled`. So the moment the
 * engine came on for calibration, honest players would have started seeing their
 * withdrawals stop auto-approving — an automated, user-visible action taken on
 * thresholds that were, by the definition of that stage, not yet calibrated.
 *
 * A delayed payout is the effect a player notices first and complains about
 * loudest. It belongs behind the same flag as the accusation it anticipates.
 */
@Component
class PayoutHoldAdapter(
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val riskService: FairPlayRiskService,
    private val collusionHoldService: CollusionHoldService,
    private val userRepository: UserRepository,
    private val properties: TribunalAutoDetectProperties,
    private val antiCheat: AntiCheatProperties,
) : PayoutHoldPort {
    override fun holdReason(userId: Long): String? {
        // Before the user lookup: with the system off this must cost nothing,
        // because it runs on every withdrawal request and every approval.
        if (!antiCheat.enabled) return null

        val nickname = userRepository.findById(userId).orElse(null)?.nickname ?: return null

        if (hasOpenEngineCase(nickname)) {
            return "A fair-play review of this account is in progress"
        }

        if (properties.enabled && isAwaitingFairPlayReview(nickname)) {
            return "Recent staked games are still being reviewed for fair play"
        }

        // Collusion: this account, or an account the link graph puts with it.
        // Deliberately vague, like every reason here — it is shown to the user
        // and stored on the withdrawal, and "we matched your payout address to
        // another account" is a tuning oracle.
        if (collusionHoldService.isUnderReview(userId)) {
            return "Account activity is under review"
        }

        return null
    }

    private fun hasOpenEngineCase(nickname: String): Boolean =
        tribunalCaseRepository.existsByAccusedNicknameAndTypeAndStatus(
            nickname,
            TribunalCaseType.ENGINE_ASSISTANCE,
            CaseStatus.OPEN,
        )

    /**
     * Whether the detector's current reading of the account is bad enough to
     * finish looking at before the money leaves.
     *
     * Deliberately the same aggregate a case would be opened on, one step below
     * the threshold that opens it: a run that is heading towards a case should
     * not be able to cash out in the hours before the next scan.
     */
    private fun isAwaitingFairPlayReview(nickname: String): Boolean {
        val assessment = riskService.assess(nickname) ?: return false

        return assessment.qualifies || assessment.aggregateRisk >= properties.holdRisk
    }
}
