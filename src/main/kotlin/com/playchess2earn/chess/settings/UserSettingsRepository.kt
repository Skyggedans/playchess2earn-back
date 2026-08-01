package com.playchess2earn.chess.settings

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface UserSettingsRepository : JpaRepository<UserSettings, Long> {
    fun findByUserId(userId: Long): UserSettings?

    /** Settings rows for a batch of users (leaderboard rows); missing users use defaults. */
    fun findByUserIdIn(userIds: Collection<Long>): List<UserSettings>

    /**
     * Targeted update of just the onboarding recording defaults, so the caller
     * doesn't have to rebuild the whole (immutable) settings entity. The row is
     * ensured to exist by the service before this runs.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "update UserSettings s set s.recordCameraDefault = :camera, s.recordScreenDefault = :screen where s.userId = :userId",
    )
    fun updateRecordingDefaults(
        @Param("userId") userId: Long,
        @Param("camera") camera: Boolean,
        @Param("screen") screen: Boolean,
    ): Int
}
