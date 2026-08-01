package com.playchess2earn.chess.onboarding

import org.springframework.data.jpa.repository.JpaRepository

interface LinkedChessAccountRepository : JpaRepository<LinkedChessAccount, Long> {
    fun findByUserIdAndPlatform(
        userId: Long,
        platform: LinkedPlatform,
    ): LinkedChessAccount?

    fun findAllByUserId(userId: Long): List<LinkedChessAccount>

    /** Duplicate-link guard: is this external identity already VERIFIED on a DIFFERENT app account? */
    fun existsByPlatformAndExternalUsernameIgnoreCaseAndStatusAndUserIdNot(
        platform: LinkedPlatform,
        externalUsername: String,
        status: LinkStatus,
        userId: Long,
    ): Boolean
}
