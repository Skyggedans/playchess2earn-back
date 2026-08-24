package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorPromoCodeRepository : JpaRepository<SponsorPromoCode, Long> {
    fun findAllByMissionId(missionId: Long): List<SponsorPromoCode>

    fun findByMissionIdAndClaimedByUserId(missionId: Long, userId: Long): SponsorPromoCode?

    /**
     * The next code nobody holds.
     *
     * Ordered by id so the pool is handed out in the order it was pasted, and
     * two racing claims contend on the same row rather than each taking a
     * different one and both believing they won — the unique constraint on
     * `(mission_id, claimed_by_user_id)` settles what is left.
     */
    fun findFirstByMissionIdAndClaimedByUserIdIsNullOrderByIdAsc(missionId: Long): SponsorPromoCode?

    fun countByMissionIdAndClaimedByUserIdIsNull(missionId: Long): Long

    fun countByMissionId(missionId: Long): Long
}
