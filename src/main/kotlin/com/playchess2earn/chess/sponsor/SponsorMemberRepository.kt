package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface SponsorMemberRepository : JpaRepository<SponsorMember, Long> {
    fun findAllBySponsorId(sponsorId: Long): List<SponsorMember>

    fun findBySponsorIdAndUserId(sponsorId: Long, userId: Long): SponsorMember?

    fun findBySponsorIdAndIsBillingTrue(sponsorId: Long): SponsorMember?

    fun countBySponsorId(sponsorId: Long): Long

    /** Every brand this person acts for — the `/brands` listing. */
    fun findAllByUserId(userId: Long): List<SponsorMember>

    fun findAllBySponsorIdAndRole(sponsorId: Long, role: SponsorRole): List<SponsorMember>

    /** Member counts for many brands in one query; a brand with nobody on it has no row. */
    @Query(
        """
        select new com.playchess2earn.chess.sponsor.SponsorMemberCount(m.sponsor.id, count(m))
          from SponsorMember m
         where m.sponsor.id in :sponsorIds
         group by m.sponsor.id
        """,
    )
    fun countBySponsorIds(@Param("sponsorIds") sponsorIds: Collection<Long>): List<SponsorMemberCount>
}

data class SponsorMemberCount(val sponsorId: Long, val members: Long)
