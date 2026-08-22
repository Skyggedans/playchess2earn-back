package com.playchess2earn.chess.sponsor

/**
 * What a person may do on behalf of a brand.
 *
 * A brand is not an account — it is a company operated by real accounts, and
 * every action it takes is signed by one of them (see
 * [SponsorAuditEvent]). That is the invariant the roles exist to serve: there
 * is no way to act "as the brand" without a person behind it.
 *
 * Spending is deliberately narrower than editing. A [MANAGER] runs campaigns
 * and composes placements; committing the brand's money is [OWNER] and
 * [FINANCE] only, because the money leaves a named human's balance.
 *
 * Adding a value REQUIRES a Flyway migration widening the
 * `sponsor_members.role` CHECK constraint.
 */
enum class SponsorRole(
    val canEditBrand: Boolean,
    val canSpend: Boolean,
    val canManageMembers: Boolean,
) {
    OWNER(canEditBrand = true, canSpend = true, canManageMembers = true),
    MANAGER(canEditBrand = true, canSpend = false, canManageMembers = false),
    FINANCE(canEditBrand = false, canSpend = true, canManageMembers = false),
    ANALYST(canEditBrand = false, canSpend = false, canManageMembers = false),
    ;

    /** Whether this role may be the one whose balance the brand's escrow sits on. */
    val canBeBilling: Boolean get() = canSpend
}
