package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorConsentRepository : JpaRepository<SponsorConsent, Long> {
    fun findByUserIdAndSponsorIdAndPurpose(
        userId: Long,
        sponsorId: Long,
        purpose: SponsorConsentPurpose,
    ): SponsorConsent?

    fun findAllByUserIdOrderByIdDesc(userId: Long): List<SponsorConsent>

    /** What a brand may actually act on: granted, and not taken back. */
    fun findAllBySponsorIdAndWithdrawnAtIsNull(sponsorId: Long): List<SponsorConsent>
}
