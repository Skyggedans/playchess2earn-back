package com.playchess2earn.chess.settings

import org.springframework.data.jpa.repository.JpaRepository


interface UserSettingsRepository : JpaRepository<UserSettings, Long> {
    fun findByUserId(userId: Long): UserSettings?

    /** Settings rows for a batch of users (leaderboard rows); missing users use defaults. */
    fun findByUserIdIn(userIds: Collection<Long>): List<UserSettings>
}
