package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDate
import java.util.Date

interface SponsorMissionClaimRepository : JpaRepository<SponsorMissionClaim, Long> {
    fun findByMissionIdAndUserIdAndPeriod(
        missionId: Long,
        userId: Long,
        period: LocalDate,
    ): SponsorMissionClaim?

    fun findAllByMissionId(missionId: Long): List<SponsorMissionClaim>

    fun findAllByUserIdAndStateIn(
        userId: Long,
        states: Collection<MissionClaimState>,
    ): List<SponsorMissionClaim>

    fun countByMissionIdAndState(missionId: Long, state: MissionClaimState): Long

    /**
     * What a tournament's missions have paid out, in one scan.
     *
     * Counted at the claim rather than summed from `sponsor_missions.paid`
     * because the same pass has to answer three different questions — the
     * day's claims, the lifetime total, and how many distinct people were
     * paid — and only the claim rows carry all three.
     *
     * Restricted to the missions attached to this event. Campaign-wide
     * missions carry no `tournament_id` at all, so they are outside this
     * number by construction, and the panel says so.
     */
    @Query(
        value =
            "select " +
                "count(*) filter (where c.paid_at >= :since) as claimed_today, " +
                "coalesce(sum(c.amount) filter (where c.paid_at >= :since), 0) as paid_today, " +
                "coalesce(sum(c.amount), 0) as paid_total, " +
                "count(distinct c.user_id) as players " +
                "from sponsor_mission_claims c " +
                "join sponsor_missions m on m.id = c.mission_id " +
                "where m.tournament_id = :tournamentId and c.state = 'PAID'",
        nativeQuery = true,
    )
    fun payoutSummary(
        @Param("tournamentId") tournamentId: String,
        @Param("since") since: Date,
    ): MissionPayoutRow

    /**
     * Moves one claim to PAID, and only from CLAIMABLE.
     *
     * A conditional update rather than a read-then-write: zero rows means
     * another node got there first, which is the signal to stop rather than to
     * retry — the discipline `TournamentRepository.transition` already sets.
     * Without it, two clicks half a second apart both read CLAIMABLE and both
     * pay.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        update SponsorMissionClaim c
           set c.state = com.playchess2earn.chess.sponsor.MissionClaimState.PAID,
               c.paidAt = :paidAt
         where c.id = :id
           and c.state = com.playchess2earn.chess.sponsor.MissionClaimState.CLAIMABLE
        """,
    )
    fun markPaid(@Param("id") id: Long, @Param("paidAt") paidAt: Date): Int

    /**
     * Who holds an open claim on this mission, ACTIVE or CLAIMABLE, each
     * once: a per-day mission gives a player a claim a day (EG-597).
     *
     * The players a FUND frame goes to, and nobody else. A player with no
     * claim must not learn about a mission at all, and a paid or lapsed claim
     * has nothing left to collect.
     */
    @Query(
        """
        select distinct c.userId
          from SponsorMissionClaim c
         where c.mission.id = :missionId
           and c.state in (
               com.playchess2earn.chess.sponsor.MissionClaimState.ACTIVE,
               com.playchess2earn.chess.sponsor.MissionClaimState.CLAIMABLE
           )
        """,
    )
    fun openHolderIds(@Param("missionId") missionId: Long): List<Long>
}

/** One row of [SponsorMissionClaimRepository.payoutSummary]. */
interface MissionPayoutRow {
    fun getClaimedToday(): Long

    fun getPaidToday(): java.math.BigDecimal

    fun getPaidTotal(): java.math.BigDecimal

    fun getPlayers(): Long
}
