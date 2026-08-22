package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.shared.reputation.ReputationBand
import com.playchess2earn.chess.shared.reputation.ReputationStanding
import com.playchess2earn.chess.shared.reputation.ReputationStandingPort
import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Component

/**
 * Exposes a player's reputation standing to the modules that gate on it,
 * implementing `shared`'s [ReputationStandingPort] so none of them depend on
 * `reputation`. Mirrors [AccountLockAdapter] exactly.
 */
@Component
class ReputationStandingAdapter(
    private val reputationQueryService: ReputationQueryService,
    private val reputationEventRepository: ReputationEventRepository,
    private val userRepository: UserRepository,
) : ReputationStandingPort {
    override fun standingFor(userId: Long): ReputationStanding? {
        val score = reputationQueryService.scoreFor(userId) ?: return null
        val band = ReputationBand.of(score)

        return ReputationStanding(
            score = score,
            band = band,
            reverificationRequired = band.isAtOrBelow(ReputationBand.RESTRICTED) && needsFreshConfirmation(userId),
        )
    }

    /**
     * Whether the address of record has been confirmed SINCE the penalty that put
     * the account here.
     *
     * Keyed on the most recent penalty rather than on a flag, so it needs no new
     * column and cannot go stale: a further sanction re-arms it by itself, and
     * confirming clears it by itself. An account that has never been penalised
     * cannot be here at all, so a missing penalty means nothing to re-confirm.
     */
    private fun needsFreshConfirmation(userId: Long): Boolean {
        val penalty =
            reputationEventRepository.findFirstByUserIdAndDeltaLessThanOrderByCreatedAtDesc(userId, 0)
                ?: return false
        val penalisedAt = penalty.createdAt ?: return false
        val confirmedAt = userRepository.findById(userId).orElse(null)?.emailConfirmedAt ?: return true

        return confirmedAt.before(penalisedAt)
    }
}
