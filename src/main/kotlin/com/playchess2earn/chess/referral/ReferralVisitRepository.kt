package com.playchess2earn.chess.referral

import org.springframework.data.jpa.repository.JpaRepository


interface ReferralVisitRepository : JpaRepository<ReferralVisit, Long> {
    fun countByCode(code: String): Long

    fun existsByCodeAndVisitorKey(code: String, visitorKey: String): Boolean
}
