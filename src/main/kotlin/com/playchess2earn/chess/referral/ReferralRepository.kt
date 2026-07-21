package com.playchess2earn.chess.referral

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.*

/** One referrer's standing in the monthly leaderboard, straight from the group-by. */
interface ReferralLeaderboardRow {
    val referrerId: Long
    val activeCount: Long
    val earned: BigDecimal
}

interface ReferralRepository : JpaRepository<Referral, Long> {
    fun findByInviteeId(inviteeId: Long): Referral?

    fun findAllByReferrerIdOrderByCreatedAtDesc(referrerId: Long): List<Referral>

    fun countByReferrerId(referrerId: Long): Long

    fun countByReferrerIdAndStatus(
        referrerId: Long,
        status: ReferralStatus,
    ): Long

    /** Activated referrals whose clearing window has passed but which haven't been paid out yet. */
    fun findAllByStatusAndCreditedAtIsNullAndAvailableAtLessThanEqual(
        status: ReferralStatus,
        availableAt: Date,
    ): List<Referral>

    /**
     * This month's ranking, ordered by active invitees then by earnings.
     * Restricted to referrers with at least one activation in the window, so the
     * result set is small enough for [ReferralQueryService] to rank in memory
     * and splice the caller's own row in. A windowed `RANK()` is the follow-up
     * if that ever stops being true.
     */
    @Query(
        """
        select r.referrer.id as referrerId,
               count(r) as activeCount,
               coalesce(sum(r.rewardAmount), 0) as earned
        from Referral r
        where r.status = com.playchess2earn.chess.referral.ReferralStatus.ACTIVE
          and r.activatedAt >= :monthStart
        group by r.referrer.id
        order by count(r) desc, coalesce(sum(r.rewardAmount), 0) desc
        """,
    )
    fun leaderboardSince(
        @Param("monthStart") monthStart: Date,
    ): List<ReferralLeaderboardRow>
}
