package com.playchess2earn.chess.settings

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface UserSettingsRepository : JpaRepository<UserSettings, Long> {
    fun findByUserId(userId: Long): UserSettings?

    /** Settings rows for a batch of users (leaderboard rows); missing users use defaults. */
    fun findByUserIdIn(userIds: Collection<Long>): List<UserSettings>

    /** The players who turned the weekly digest on, in id order (EG-765). */
    @Query("select s.userId from UserSettings s where s.weeklyDigest = true order by s.userId")
    fun findWeeklyDigestUserIds(): List<Long>

    /**
     * Targeted update of just the onboarding recording defaults, so the caller
     * doesn't have to rebuild the whole (immutable) settings entity. The row is
     * ensured to exist by the service before this runs.
     */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "update UserSettings s set s.recordCameraDefault = :camera, s.recordScreenDefault = :screen where s.userId = :userId",
    )
    fun updateRecordingDefaults(
        @Param("userId") userId: Long,
        @Param("camera") camera: Boolean,
        @Param("screen") screen: Boolean,
    ): Int

    /**
     * What a self-exclusion does to a player's visibility and their inbox.
     *
     * A targeted update rather than a rebuilt entity, for the reason
     * [updateRecordingDefaults] gives — and because this runs from an event
     * listener, where quietly rewriting fifteen unrelated columns from a stale
     * read would be a real risk.
     *
     * The one email left on is deposits/withdrawals: the exclusion dialog
     * promises "all emails stop, except payout confirmations", and that is the
     * category the payout confirmation belongs to.
     */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update UserSettings s
        set s.onlineVisibility = com.playchess2earn.chess.shared.privacy.AudiencePolicy.NOBODY,
            s.challengePolicy = com.playchess2earn.chess.shared.privacy.AudiencePolicy.NOBODY,
            s.messagePolicy = com.playchess2earn.chess.shared.privacy.AudiencePolicy.NOBODY,
            s.weeklyDigest = false,
            s.notifyYourMoveEmail = false,
            s.notifyFriendChallengesEmail = false,
            s.notifyFriendsSocialEmail = false,
            s.notifyTournamentStartingEmail = false,
            s.notifyPairingsEmail = false,
            s.notifyStakeSettledEmail = false,
            s.notifyTribunalEmail = false,
            s.showInPromoWinners = false
        where s.userId = :userId
        """,
    )
    fun withdrawFromView(@Param("userId") userId: Long): Int
}
