package com.playchess2earn.chess.shared.kyc

import java.util.Date

/** Where an account stands in identity verification. */
enum class KycStatus {
    /** Nothing has ever been submitted. */
    NOT_STARTED,

    /** Documents are being collected; the user has not sent them for review. */
    DRAFT,

    /** Submitted and waiting for a person to look. */
    IN_REVIEW,

    /**
     * A person read the documents and accepted them.
     *
     * Permanent: there is no revocation, and a unique index enforces at most one
     * approval per account. Rules that stop reading an account's history once it
     * is verified depend on that — see `CryptoWithdrawalService.lifetimeWithdrawnUsd`.
     */
    APPROVED,

    /** A person read the documents and did not accept them. Re-submittable. */
    REJECTED,
}

/** An account's verification standing as the modules that gate on it see it. */
data class KycStanding(
    val status: KycStatus,
    val submittedAt: Date? = null,
    val decidedAt: Date? = null,
) {
    val isVerified: Boolean get() = status == KycStatus.APPROVED
}

/**
 * Supplies an account's verification standing.
 *
 * Declared in `shared` rather than in the module that answers it, the way
 * [com.playchess2earn.chess.shared.reputation.ReputationStandingPort] is: `crypto`
 * gates a withdrawal allowance on this and must not gain an edge into `kyc` to
 * ask. The implementing adapter lives in `kyc`.
 *
 * Non-null, unlike the reputation port: an account with no row has a definite
 * standing — [KycStatus.NOT_STARTED] — rather than an absent one, and every
 * caller would otherwise write the same fallback.
 */
interface KycStandingPort {
    fun standingFor(userId: Long): KycStanding
}
