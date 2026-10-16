package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.Date

interface SponsorCampaignRepository : JpaRepository<SponsorCampaign, Long> {
    /** A brand's campaigns, the one created last first — by time, never by id (EG-513). */
    fun findAllBySponsorIdOrderByCreatedAtDescIdDesc(sponsorId: Long): List<SponsorCampaign>

    /**
     * The campaigns in [status] whose term ended at or before [endsAt] —
     * what the term sweep closes — the longest overdue first. A campaign
     * without a term never matches.
     */
    fun findAllByStatusAndEndsAtLessThanEqualOrderByEndsAtAscIdAsc(
        status: SponsorCampaignStatus,
        endsAt: Date,
    ): List<SponsorCampaign>

    /**
     * Sets [amount] of the mission budget aside for a new mission, if it still
     * fits: 1 when it did, 0 when the missions would promise more than the
     * campaign set aside.
     *
     * `committedMissions` is written only here and in [releaseFromMissions]
     * (EG-532). A read-then-save let two missions created at once both find
     * room, and a save of any copy of the campaign wrote back the total it
     * had read.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update SponsorCampaign c
           set c.committedMissions = c.committedMissions + :amount
         where c.id = :id
           and c.committedMissions + :amount <= c.missionBudget
        """,
    )
    fun commitToMissions(
        @Param("id") id: Long,
        @Param("amount") amount: BigDecimal,
    ): Int

    /**
     * Adds an attached event's [boost] to what the campaign has committed, if
     * it still fits the prize-boost budget: 1 when it did, 0 when the campaign
     * would commit more than it promised.
     *
     * `committedBoost` is written only here (EG-552). A read-then-save let two
     * tournaments attached at once both find room, and the second save wrote
     * back the total it had read, losing the first one's boost.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update SponsorCampaign c
           set c.committedBoost = c.committedBoost + :boost
         where c.id = :id
           and c.committedBoost + :boost <= c.prizeBoostBudget
        """,
    )
    fun commitBoost(
        @Param("id") id: Long,
        @Param("boost") boost: BigDecimal,
    ): Int

    /** Gives back what a deleted mission had set aside. */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update SponsorCampaign c
           set c.committedMissions = case when c.committedMissions > :amount then c.committedMissions - :amount else 0 end
         where c.id = :id
        """,
    )
    fun releaseFromMissions(
        @Param("id") id: Long,
        @Param("amount") amount: BigDecimal,
    ): Int
}
