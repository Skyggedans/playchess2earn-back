package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.crypto.CryptoDeposit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

/** One account's use of a shared value — an address, an IP, a browser string. */
interface AccountLinkRow {
    fun getUserId(): Long

    fun getNetwork(): String?

    fun getRawValue(): String?
}

/** One referrer→invitee edge. */
interface ReferralEdgeRow {
    fun getReferrerId(): Long

    fun getInviteeId(): Long
}

/**
 * Everything the account-link graph reads, in one place.
 *
 * Native and reaching across module tables because the alternative is a
 * projection method on four other modules' repositories for the sole benefit of
 * this one — the same trade-off `FairPlayReportRepository.findRoundsNeedingScoring`
 * already makes.
 *
 * **Nothing here is windowed and nothing is deduplicated in SQL.** Addresses
 * arrive in per-network formats that need a Base58 decode to compare, so the
 * normalisation and the grouping both happen in Kotlin; these queries hand over
 * raw rows and nothing else.
 *
 * Bound to [CryptoDeposit] only so Spring Data has an entity to attach to.
 */
interface AccountLinkSourceRepository : JpaRepository<CryptoDeposit, Long> {
    @Query(
        nativeQuery = true,
        value = """
            SELECT d.user_id AS userId, d.network AS network, d.from_address AS rawValue
            FROM crypto_deposits d
            WHERE d.from_address IS NOT NULL
        """,
    )
    fun findDepositFundingSources(): List<AccountLinkRow>

    @Query(
        nativeQuery = true,
        value = """
            SELECT w.user_id AS userId, w.network AS network, w.to_address AS rawValue
            FROM crypto_withdrawals w
            WHERE w.to_address IS NOT NULL
        """,
    )
    fun findWithdrawalDestinations(): List<AccountLinkRow>

    /**
     * Sign-in fingerprints. `network` is null here — the value is an IP, not a
     * chain address, and needs no normalisation beyond trimming.
     *
     * Only rows that carry an IP at all: it is written on login and OAuth, and a
     * plain token refresh does not touch it.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT s.user_id AS userId, NULL AS network, s.ip_address AS rawValue
            FROM auth_sessions s
            WHERE s.ip_address IS NOT NULL
        """,
    )
    fun findSessionAddresses(): List<AccountLinkRow>

    /** IP and browser together — a narrower claim than the IP alone. */
    @Query(
        nativeQuery = true,
        value = """
            SELECT s.user_id AS userId,
                   NULL AS network,
                   concat(s.ip_address, '|', coalesce(s.user_agent, '')) AS rawValue
            FROM auth_sessions s
            WHERE s.ip_address IS NOT NULL AND s.user_agent IS NOT NULL
        """,
    )
    fun findSessionFingerprints(): List<AccountLinkRow>

    /**
     * The cleanest structural edge in the system: two hard foreign keys in one
     * row, with one referrer per invitee, so the referral graph is a forest and
     * a ring shows up as a wide star rather than a cycle.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT r.referrer_id AS referrerId, r.invitee_id AS inviteeId
            FROM referrals r
            WHERE r.referrer_id IS NOT NULL AND r.invitee_id IS NOT NULL
        """,
    )
    fun findReferralEdges(): List<ReferralEdgeRow>
}
