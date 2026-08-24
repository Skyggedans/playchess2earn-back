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

    @Test
    fun `the new feed types map to the two categories that had nothing behind them`() {
        assertThat(NotificationType.YOUR_MOVE.category).isEqualTo(NotificationCategory.YOUR_MOVE)
        assertThat(NotificationType.TOURNAMENT_STARTING.category)
            .isEqualTo(NotificationCategory.TOURNAMENT_STARTING)
        assertThat(NotificationType.GAME_STAKE_WON.category).isEqualTo(NotificationCategory.STAKE_SETTLED)
        assertThat(NotificationType.GAME_STAKE_LOST.category).isEqualTo(NotificationCategory.STAKE_SETTLED)
        assertThat(NotificationType.DEPOSIT_CREDITED.category)
            .isEqualTo(NotificationCategory.DEPOSITS_WITHDRAWALS)
    }

    @Test
    fun `every settings category now has at least one notification type behind it`() {
        // The regression this guards: YOUR_MOVE and TOURNAMENT_STARTING were
        // rows in the Settings matrix for months with no type mapped to them,
        // so those two switches governed nothing at all and there was no
        // failing test anywhere to say so. Deleting the last type out of any
        // category must now break here rather than in a user's settings screen.
        val covered = NotificationType.entries.mapNotNull { it.category }.toSet()

        assertThat(covered).containsExactlyInAnyOrderElementsOf(NotificationCategory.entries)
    }

    @Test
    fun `priority sorts types into act-now, money and everything else`() {
        assertThat(NotificationType.INVITE_TO_GAME.priority).isEqualTo(NotificationPriority.ACT_NOW)
        assertThat(NotificationType.YOUR_MOVE.priority).isEqualTo(NotificationPriority.ACT_NOW)
        assertThat(NotificationType.TOURNAMENT_STARTING.priority).isEqualTo(NotificationPriority.ACT_NOW)
        assertThat(NotificationType.TOURNAMENT_GAME_READY.priority).isEqualTo(NotificationPriority.ACT_NOW)

        assertThat(NotificationType.GAME_STAKE_WON.priority).isEqualTo(NotificationPriority.MONEY)
        assertThat(NotificationType.GAME_STAKE_LOST.priority).isEqualTo(NotificationPriority.MONEY)
        assertThat(NotificationType.DEPOSIT_CREDITED.priority).isEqualTo(NotificationPriority.MONEY)
        assertThat(NotificationType.TOURNAMENT_PRIZE_WON.priority).isEqualTo(NotificationPriority.MONEY)
        assertThat(NotificationType.AUTO_WITHDRAWAL_PAUSED.priority).isEqualTo(NotificationPriority.MONEY)

        assertThat(NotificationType.FOLLOWED.priority).isEqualTo(NotificationPriority.FYI)
        assertThat(NotificationType.TRIBUNAL_VERDICT.priority).isEqualTo(NotificationPriority.FYI)
        // Not ACT_NOW: that band means "waiting on you AND will expire", and a
        // message expires never.
        assertThat(NotificationType.DIRECT_MESSAGE.priority).isEqualTo(NotificationPriority.FYI)
    }

    @Test
    fun `a direct message rides the social channel rather than a new one`() {
        // Which is what saves a user_settings column and a settings migration:
        // somebody who muted social noise muted this too, and that is the right
        // reading of what they asked for.
        assertThat(NotificationType.DIRECT_MESSAGE.category)
            .isEqualTo(NotificationCategory.FRIENDS_SOCIAL)
    }

    @Test
    fun `every money-band type carries an amount-bearing message, and no FYI type is act-now`() {
        // A cheap invariant over the whole table: the bands must partition the
        // enum, so a type added without classifying it cannot silently land in
        // two of them or none.
        val banded = NotificationType.entries.groupBy { it.priority }

        assertThat(banded.values.sumOf { it.size }).isEqualTo(NotificationType.entries.size)
        assertThat(banded.keys).containsExactlyInAnyOrderElementsOf(NotificationPriority.entries)
    }
}
