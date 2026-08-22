package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.User
import java.math.BigDecimal

/**
 * Everything `tournament` needs to know about a brand in order to charge it.
 *
 * Declared **here, in the consumer**, with the adapter in `sponsor` — which
 * already depends on `tournament` for the event rows its public page renders.
 * The edge therefore points one way only and no module cycle forms. Same
 * doctrine as [TrophyPort] and [ReferralPort] over in `game`.
 *
 * The surface is one method on purpose. The traffic in the other direction —
 * a brand page listing its events, with pools, entrants and winners — is a fat
 * read, and a port for that would mean re-declaring most of `TournamentCardDto`
 * inside `sponsor`. That direction stays a direct call.
 */
interface SponsorPort {
    /**
     * The brand [actorUserId] may commit money for, or **null** — which means
     * refuse the sponsorship outright, not carry on without it.
     *
     * Null covers every reason at once: no such brand, the caller is not a
     * member, their role cannot spend, the brand is not verified, its category
     * is one we do not carry, or nobody is set to be billed.
     */
    fun resolveFunding(sponsorId: Long, actorUserId: Long): SponsorFunding?
}

/**
 * A brand's terms at the moment a tournament is created.
 *
 * Everything here is snapshotted onto the tournament row rather than joined at
 * read time. A brand that rebrands next year must not silently repaint the
 * header of an event that ran under the old mark — and at settlement, months
 * later, the money must go against the person who was actually charged, not
 * whoever holds billing by then.
 */
data class SponsorFunding(
    val sponsorId: Long,
    val slug: String,
    val name: String,
    val logoUrl: String?,
    val accent: String?,
    /** Whose balance carries the brand's escrow. A real, named person. */
    val funder: User,
    val maxBoostUsd: BigDecimal,
    val minBoostUsd: BigDecimal,
    /**
     * `sponsor.enforce && money.enforce`, computed inside `sponsor` so
     * `tournament` never reads `SponsorProperties` — which would be a real
     * import edge for the sake of one boolean.
     */
    val moneyAllowed: Boolean,
)
