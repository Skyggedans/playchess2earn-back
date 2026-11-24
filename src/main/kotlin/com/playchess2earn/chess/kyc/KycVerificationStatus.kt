package com.playchess2earn.chess.kyc

/**
 * Lifecycle of one verification attempt, as stored.
 *
 * Distinct from [com.playchess2earn.chess.shared.kyc.KycStatus], which is what
 * other modules and the client see: that one has a NOT_STARTED value for an
 * account with no row at all, which is a state no row can be in. Keeping them
 * apart means "no attempt exists" cannot be written to a column.
 *
 * Adding a value needs a Flyway migration widening the `kyc_verifications.status`
 * CHECK (V21/V29 pattern) — ddl-auto will not.
 */
enum class KycVerificationStatus {
    /** Documents are being collected. Not yet anybody's problem to review. */
    DRAFT,

    /** Sent for review and waiting for a person. */
    PENDING,

    /** Accepted. At most one per account, enforced by a unique index. */
    APPROVED,

    /** Refused, with a reason on the documents that failed. Re-submittable. */
    REJECTED,

    /**
     * The reviewer approved the photographs, but the document is the one another
     * account was verified with (EG-844). Held for a person to decide, never
     * approved by itself; the player reads it as still in review and is not told
     * which account matched.
     */
    DUPLICATE_SUSPECTED,
    ;

    /** Whether this attempt still occupies the account's one open slot. */
    val isOpen: Boolean get() = this in OPEN_STATUSES

    companion object {
        val OPEN_STATUSES = listOf(DRAFT, PENDING, DUPLICATE_SUSPECTED)
    }
}
