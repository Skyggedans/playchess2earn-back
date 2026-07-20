package com.playchess2earn.chess.referral

import org.springframework.data.jpa.repository.JpaRepository


interface ReferralCodeRepository : JpaRepository<ReferralCode, Long> {
    fun findByUserId(userId: Long): ReferralCode?

    fun findAllByUserIdIn(userIds: Collection<Long>): List<ReferralCode>

    fun findByCode(code: String): ReferralCode?

    fun existsByCode(code: String): Boolean
}
