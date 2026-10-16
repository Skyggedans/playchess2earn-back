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
     * What the term sweep looks at (EG-606, EG-605): the live campaigns whose
     * term ended at or before [now], and the live campaigns without a term that
     * hold events. A campaign without a term usually closes on its last
     * receipt, but an event that ended with no sponsor money never sends one,
     * so nothing else would ever close it. The longest overdue first, then the
     * ones without a term; the id only breaks a tie (EG-513).
     */
    @Query(
        """
        select c from SponsorCampaign c
         where c.status = :status
           and (c.endsAt <= :now
                or (c.endsAt is null and exists (select 1 from SponsorCampaignEvent e where e.campaign = c)))
         order by c.endsAt asc nulls last, c.id asc
        """,
    )
    fun findAllToSweep(
        @Param("status") status: SponsorCampaignStatus,
        @Param("now") now: Date,
    ): List<SponsorCampaign>

    /**
     * The brand [id] belongs to, without loading the campaign: a writer locks
     * the brand's row first and reads the campaign after (EG-605), and a
     * campaign loaded before the lock would be the one from before the wait.
     */
    @Query("select c.sponsor.id from SponsorCampaign c where c.id = :id")
    fun findSponsorIdById(
        @Param("id") id: Long,
    ): Long?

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
