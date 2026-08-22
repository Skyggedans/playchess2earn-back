package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal

interface SponsorSettlementRepository : JpaRepository<SponsorSettlement, Long> {
    fun existsByTournamentId(tournamentId: String): Boolean

    fun findAllBySponsorIdOrderByPaidAtDesc(sponsorId: Long): List<SponsorSettlement>

    /** Total the brand has actually put into prize pools. Null until it has settled one. */
    @Query("select sum(s.boostPaid) from SponsorSettlement s where s.sponsorId = :sponsorId")
    fun totalPaidBySponsor(@Param("sponsorId") sponsorId: Long): BigDecimal?

    fun countBySponsorId(sponsorId: Long): Long

    /** What came back to the brand — unfilled places and cancelled events. */
    @Query("select sum(s.boostRefunded) from SponsorSettlement s where s.sponsorId = :sponsorId")
    fun totalRefundedBySponsor(@Param("sponsorId") sponsorId: Long): BigDecimal?
}
