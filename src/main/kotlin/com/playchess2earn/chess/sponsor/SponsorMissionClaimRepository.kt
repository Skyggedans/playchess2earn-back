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
}
