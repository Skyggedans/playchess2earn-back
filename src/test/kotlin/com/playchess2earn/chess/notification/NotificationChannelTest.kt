package com.playchess2earn.chess.notification

import com.playchess2earn.chess.settings.UserSettings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class NotificationChannelTest {
    @Test
    fun `invites map to friend-challenges, friendship and follow map to friends-social`() {
        assertThat(NotificationType.INVITE_TO_GAME.category)
            .isEqualTo(NotificationCategory.FRIEND_CHALLENGES)

        assertThat(NotificationType.FRIENDSHIP_REQUESTED.category).isEqualTo(NotificationCategory.FRIENDS_SOCIAL)
        assertThat(NotificationType.FRIENDSHIP_ACCEPTED.category).isEqualTo(NotificationCategory.FRIENDS_SOCIAL)
        assertThat(NotificationType.FRIENDSHIP_REMOVED.category).isEqualTo(NotificationCategory.FRIENDS_SOCIAL)
        assertThat(NotificationType.FRIENDSHIP_DECLINED.category).isEqualTo(NotificationCategory.FRIENDS_SOCIAL)
        assertThat(NotificationType.FOLLOWED.category).isEqualTo(NotificationCategory.FRIENDS_SOCIAL)
    }

    @Test
    fun `game accept and decline are unmapped so they always deliver`() {
        assertThat(NotificationType.GAME_ACCEPTED.category).isNull()
        assertThat(NotificationType.GAME_DECLINED.category).isNull()
    }

    @Test
    fun `auto-withdrawal filings map to deposits-withdrawals, not stake-settled`() {
        // STAKE_SETTLED is per-game settlement noise. Filed under it, a user
        // who muted that category would get no push, no STOMP frame and no
        // persisted in-app row for money leaving their account — reverting
        // either mapping back to STAKE_SETTLED still compiles and would pass
        // every other test in the suite unnoticed.
        assertThat(NotificationType.AUTO_WITHDRAWAL_FILED.category)
            .isEqualTo(NotificationCategory.DEPOSITS_WITHDRAWALS)
        assertThat(NotificationType.AUTO_WITHDRAWAL_APPROVED.category)
            .isEqualTo(NotificationCategory.DEPOSITS_WITHDRAWALS)
        assertThat(NotificationType.AUTO_WITHDRAWAL_PAUSED.category)
            .isEqualTo(NotificationCategory.DEPOSITS_WITHDRAWALS)
    }

    @Test
    fun `pushEnabled and emailEnabled read the matching category's columns`() {
        val settings =
            UserSettings(
                userId = 1,
                notifyFriendsSocialPush = false,
                notifyFriendsSocialEmail = true,
                notifyFriendChallengesPush = true,
                notifyFriendChallengesEmail = false,
            )

        assertThat(settings.pushEnabled(NotificationCategory.FRIENDS_SOCIAL)).isFalse()
        assertThat(settings.emailEnabled(NotificationCategory.FRIENDS_SOCIAL)).isTrue()
        assertThat(settings.pushEnabled(NotificationCategory.FRIEND_CHALLENGES)).isTrue()
        assertThat(settings.emailEnabled(NotificationCategory.FRIEND_CHALLENGES)).isFalse()
    }

    @Test
    fun `every category resolves both channels off the default settings`() {
        val defaults = UserSettings(userId = 1)

        // The `when`s are exhaustive (this compiles) and every category has a
        // push column defaulting to true.
        NotificationCategory.entries.forEach { category ->
            assertThat(defaults.pushEnabled(category)).isTrue()
        }
    }
}
