package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorMemberRepository : JpaRepository<SponsorMember, Long> {
    fun findAllBySponsorId(sponsorId: Long): List<SponsorMember>

    fun findBySponsorIdAndUserId(sponsorId: Long, userId: Long): SponsorMember?

    fun findBySponsorIdAndIsBillingTrue(sponsorId: Long): SponsorMember?

    fun countBySponsorId(sponsorId: Long): Long

    /** Every brand this person acts for — the `/brands` listing. */
    fun findAllByUserId(userId: Long): List<SponsorMember>

    fun findAllBySponsorIdAndRole(sponsorId: Long, role: SponsorRole): List<SponsorMember>
}
