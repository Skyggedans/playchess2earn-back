package com.playchess2earn.chess.sponsor

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository

interface SponsorRepository :
    JpaRepository<Sponsor, Long>,
    SponsorRowLock {
    fun findBySlug(slug: String): Sponsor?

    fun existsBySlug(slug: String): Boolean

    /** The public directory. Ordered by name so the listing is stable between polls. */
    fun findAllByStatusOrderByNameAsc(status: SponsorStatus, pageable: Pageable): Page<Sponsor>

    /** Every brand in one state, in no particular order -- the caller sorts by what it knows. */
    fun findAllByStatus(status: SponsorStatus): List<Sponsor>

    fun countByStatus(status: SponsorStatus): Long
}
