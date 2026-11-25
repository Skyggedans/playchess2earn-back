package com.playchess2earn.chess.telegramauth

import org.springframework.data.jpa.repository.JpaRepository

interface UserTelegramAccountRepository : JpaRepository<UserTelegramAccount, Long> {
    fun findByTelegramId(telegramId: Long): UserTelegramAccount?
}
