package com.playchess2earn.chess.shared.reputation

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Duration

/** How a player's payouts are released, given their band. */
enum class ReputationPayoutPolicy {
    /** Nothing in the way — the ordinary auto-approval rules apply. */
    NORMAL,

    /** Auto-approval, but only after [ReputationGatingProperties.warningPayoutDelay]. */
    DELAYED,

    /** Never auto-approved. Every payout waits for a human, whatever the amount. */
    MANUAL,
}

/**
 * Turns a reputation band into the limits the profile says it carries.
 *
 * Until this existed, the band was a coloured label: the perks table promised
 * "stake capped at $10 · withdrawals held 48 h" and "no tournaments · payouts
 * reviewed before release", and nothing anywhere enforced a word of it.
 *
 * The throw site, modelled on
 * [com.playchess2earn.chess.shared.responsible.ResponsibleGuard] and
 * [com.playchess2earn.chess.shared.geo.GeoGuard], so the mapping from reason to
 * status lives in one place.
 *
 * **This never creates an account lock, and must not.** `AccountLock` is an
 * explicit, persisted decision by a panel; a band is a running score. Conflating
 * them would leave an expired timed lock reading "Suspended" forever, which is
 * exactly what `AccountLock`'s own KDoc argues against at length.
 */
@Component
class ReputationGuard(
    private val port: ReputationStandingPort,
    private val props: ReputationGatingProperties,
) {
    /**
     * Refuses a stake over the cap the player's band imposes.
     *
     * A free game and a null [userId] return before any lookup, for the same
     * reasons `ResponsibleGuard.requireStakeAllowed` does.
     *
     * **409, not 423.** The refusal is about THIS request: a smaller stake goes
     * through, and the player is not barred from the board. 403 is deliberately
     * unused — it belongs to geo and means "not you, your country".
     */
    fun requireStakeAllowed(
        userId: Long?,
        betUsd: BigDecimal,
    ) {
        if (!props.enforce || userId == null || betUsd <= BigDecimal.ZERO) return

        val standing = port.standingFor(userId) ?: return
        val band = standing.band

        if (!band.isAtOrBelow(ReputationBand.WARNING)) return

        // Checked first: a restricted account cannot stake at all until it has
        // confirmed, so telling them about the cap would send them to fix the
        // wrong thing.
        if (standing.reverificationRequired) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.REPUTATION_REVERIFY_EMAIL,
                "Confirm your e-mail again before staking",
            )
        }

        if (betUsd <= props.warningStakeCapUsd) return

        throw CodedApiException(
            HttpStatus.CONFLICT,
            ApiErrorCode.REPUTATION_STAKE_CAP,
            "Your reputation caps stakes at $${props.warningStakeCapUsd} for now",
        )
    }

    /**
     * Whether the player's band lets them into tournaments at all.
     *
     * A boolean rather than a throw, because the tournament module needs the same
     * answer twice — once to refuse a join, and once to render the "Who can play"
     * requirement list — and those two must never disagree.
     */
    fun tournamentsAllowed(userId: Long?): Boolean {
        if (!props.enforce || userId == null) return true

        val band = port.standingFor(userId)?.band ?: return true

        return !band.isAtOrBelow(ReputationBand.RESTRICTED) || props.restrictedTournaments
    }

    /**
     * How this player's payouts are released.
     *
     * RESTRICTED is what the profile calls "payouts reviewed before release" —
     * deliberately NOT the mockup's phrase "escrow-only payouts", which describes
     * nothing that exists: a withdrawal already moves available -> pending, so
     * there is no second escrow to be "only" in. This is the real, enforceable
     * reading, and the copy was changed to match it rather than the other way
     * round.
     */
    fun payoutPolicy(userId: Long?): ReputationPayoutPolicy {
        if (!props.enforce || userId == null) return ReputationPayoutPolicy.NORMAL

        val band = port.standingFor(userId)?.band ?: return ReputationPayoutPolicy.NORMAL

        return when {
            band.isAtOrBelow(ReputationBand.RESTRICTED) && props.restrictedManualPayout ->
                ReputationPayoutPolicy.MANUAL

            band.isAtOrBelow(ReputationBand.WARNING) -> ReputationPayoutPolicy.DELAYED

            else -> ReputationPayoutPolicy.NORMAL
        }
    }

    /** How long a [ReputationPayoutPolicy.DELAYED] payout waits. */
    val payoutDelay: Duration get() = props.warningPayoutDelay

    /**
     * The per-game ceiling this player's band imposes, or null when none does.
     *
     * Reported to the staking form through the responsible-play status payload,
     * so the form declines before the request rather than after — the doctrine
     * [com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort] states:
     * every number a refusal panel draws comes from a status payload, never out
     * of an error body.
     */
    fun stakeCapFor(userId: Long?): BigDecimal? {
        if (!props.enforce || userId == null) return null

        val band = port.standingFor(userId)?.band ?: return null

        return if (band.isAtOrBelow(ReputationBand.WARNING)) props.warningStakeCapUsd else null
    }
}
