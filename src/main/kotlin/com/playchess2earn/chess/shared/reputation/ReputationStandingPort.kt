package com.playchess2earn.chess.shared.reputation

/** A player's reputation as the modules that gate on it see it. */
data class ReputationStanding(
    val score: Int,
    val band: ReputationBand,
    /**
     * Whether the account has to confirm its e-mail again before staking.
     *
     * This is the honest, buildable reading of the profile's "re-verification
     * required" for a RESTRICTED account. KYC in this product is a person reading
     * uploaded photos, with no identity provider behind it and no TOTP, so
     * nothing here can re-verify a *person* by itself. What it can do is require a fresh, deliberate act on
     * the address of record after the sanction that caused the restriction.
     *
     * The copy therefore says "confirm your e-mail again before staking" and must
     * never say "re-verification": a click in an inbox is not an identity check,
     * and selling it as one would be the lie.
     */
    val reverificationRequired: Boolean = false,
)

/**
 * Supplies a player's reputation standing.
 *
 * Declared in `shared` rather than in the module that answers it, for the same
 * reason [com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort] is:
 * `lobby`, `puzzle`, `tournament` and `crypto` all gate on a band now, and four
 * consumers would otherwise mean four ports and four edges pointing at
 * `reputation`, whose only job here is to be called by them. The implementing
 * adapter lives in `reputation`.
 */
interface ReputationStandingPort {
    fun standingFor(userId: Long): ReputationStanding?
}
