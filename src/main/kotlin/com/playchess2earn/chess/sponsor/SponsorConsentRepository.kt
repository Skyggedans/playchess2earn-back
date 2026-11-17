package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorConsentRepository : JpaRepository<SponsorConsent, Long> {
    fun findByUserIdAndSponsorIdAndPurpose(
        userId: Long,
        sponsorId: Long,
        purpose: SponsorConsentPurpose,
    ): SponsorConsent?

    /**
     * Everything [userId] has agreed to, the agreement made last first: by
     * when it was granted, which a re-grant moves, and never by id (EG-513) —
     * each replica hands out ids from a block of its own.
     */
    fun findAllByUserIdOrderByGrantedAtDescIdDesc(userId: Long): List<SponsorConsent>

    /** What a brand may actually act on: granted, and not taken back. */
    fun findAllBySponsorIdAndWithdrawnAtIsNull(sponsorId: Long): List<SponsorConsent>

    /**
     * What [userId] has agreed to for [purpose] and not taken back, one row
     * per brand: the winner badges a profile may show (EG-763).
     */
    fun findAllByUserIdAndPurposeAndWithdrawnAtIsNull(
        userId: Long,
        purpose: SponsorConsentPurpose,
    ): List<SponsorConsent>
}
