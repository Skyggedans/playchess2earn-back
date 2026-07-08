package com.playchess2earn.chess.notification.push

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.transaction.annotation.Transactional


interface DeviceTokenRepository : JpaRepository<DeviceToken, Long> {
    fun findByUserId(userId: Long): List<DeviceToken>

    fun findByToken(token: String): DeviceToken?

    @Transactional
    fun deleteByToken(token: String)

    @Transactional
    fun deleteByTokenIn(tokens: Collection<String>)
}
