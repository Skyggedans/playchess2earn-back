package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal

interface SponsorMissionRepository :
    JpaRepository<SponsorMission, Long>,
    SponsorMissionRowLock {
    fun findAllByCampaignIdOrderByIdAsc(campaignId: Long): List<SponsorMission>

    /**
     * Whether a campaign has a mission of this reward type (EG-629).
     *
     * The youth gate asks only whether one of them pays money; it used to load
     * every mission of the campaign — budgets, thresholds, caps — to answer a
     * yes or no.
     */
    fun existsByCampaignIdAndRewardType(
        campaignId: Long,
        rewardType: MissionRewardType,
    ): Boolean

    /** Whether a mission of [campaignId] names [tournamentId]: what keeps an event in its draft (EG-605). */
    fun existsByCampaignIdAndTournamentId(
        campaignId: Long,
        tournamentId: String,
    ): Boolean

    /**
     * Every mission an event-scoped signal could advance.
     *
     * Campaign-wide missions have a null `tournamentId` and are matched
     * separately, so a puzzle solved during no tournament at all still counts.
     */
    fun findAllByTournamentId(tournamentId: String): List<SponsorMission>

    fun findAllByTournamentIdAndStatus(
        tournamentId: String,
        status: SponsorMissionStatus,
    ): List<SponsorMission>

    fun findAllByTemplateAndStatus(
        template: MissionTemplate,
        status: SponsorMissionStatus,
    ): List<SponsorMission>

    /**
     * Promises [reward] out of what the mission has left, if it still fits:
     * 1 when it did, 0 when the budget cannot cover it.
     *
     * The status, the promise and the payment are only ever written by these
     * conditional updates, never by a save of the row (EG-532): the check and
     * the write are one statement on the row as it stands, so of two players
     * reaching the bar at once, the second is judged against the first's
     * promise. None of them clears the persistence context; a caller that
     * reads these columns again in the same transaction reads them from the
     * database, not from the instance it holds.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update SponsorMission m
           set m.committed = m.committed + :reward
         where m.id = :id
           and m.totalBudget - m.paid - m.committed >= :reward
        """,
    )
    fun promise(
        @Param("id") id: Long,
        @Param("reward") reward: BigDecimal,
    ): Int

    /**
     * Moves [amount] from promised to paid, if the budget covers it: 1 when it
     * did, 0 when paying it would spend more than the mission was funded for
     * (`ck_sponsor_missions_spend`), which a promise made before EG-532 can
     * still ask for.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update SponsorMission m
           set m.paid = m.paid + :amount,
               m.committed = case when m.committed > :amount then m.committed - :amount else 0 end
         where m.id = :id
           and m.paid + m.refunded + :amount <= m.totalBudget
        """,
    )
    fun pay(
        @Param("id") id: Long,
        @Param("amount") amount: BigDecimal,
    ): Int

    /** An active mission whose budget or pool has run out says so. */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update SponsorMission m
           set m.status = com.playchess2earn.chess.sponsor.SponsorMissionStatus.EXHAUSTED
         where m.id = :id
           and m.status = com.playchess2earn.chess.sponsor.SponsorMissionStatus.ACTIVE
        """,
    )
    fun markExhausted(
        @Param("id") id: Long,
    ): Int

    /** Opens a launched campaign's draft missions. */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update SponsorMission m
           set m.status = com.playchess2earn.chess.sponsor.SponsorMissionStatus.ACTIVE
         where m.campaign.id = :campaignId
           and m.status = com.playchess2earn.chess.sponsor.SponsorMissionStatus.DRAFT
        """,
    )
    fun activateDrafts(
        @Param("campaignId") campaignId: Long,
    ): Int

    /**
     * Ends a mission that is not over yet: what it has not paid goes back,
     * and nothing stays promised. Worked out on the row as it stands, so a
     * claim paid a moment before counts as paid.
     */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update SponsorMission m
           set m.status = com.playchess2earn.chess.sponsor.SponsorMissionStatus.ENDED,
               m.refunded = case when m.totalBudget > m.paid then m.totalBudget - m.paid else 0 end,
               m.committed = 0
         where m.id = :id
           and m.status not in (
               com.playchess2earn.chess.sponsor.SponsorMissionStatus.ENDED,
               com.playchess2earn.chess.sponsor.SponsorMissionStatus.REFUNDED
           )
        """,
    )
    fun end(
        @Param("id") id: Long,
    ): Int

    /**
     * The mission's money and status as its row stands now (EG-597).
     *
     * Scalars, not the entity: the conditional updates above leave the
     * instance a transaction loaded as it was read, and `findById` answers
     * that same instance. What a frame tells players the fund has left is
     * read here.
     */
    @Query(
        """
        select m.totalBudget as totalBudget,
               m.paid as paid,
               m.committed as committed,
               m.status as status
          from SponsorMission m
         where m.id = :id
        """,
    )
    fun findFundById(
        @Param("id") id: Long,
    ): SponsorMissionFund?
}

/** One row of [SponsorMissionRepository.findFundById]. */
interface SponsorMissionFund {
    fun getTotalBudget(): BigDecimal

    fun getPaid(): BigDecimal

    fun getCommitted(): BigDecimal

    fun getStatus(): SponsorMissionStatus
}
