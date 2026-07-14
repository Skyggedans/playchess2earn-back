package com.playchess2earn.chess.notification

import com.playchess2earn.chess.settings.UserSettings


/**
 * The user-facing notification categories shown as rows in the Settings →
 * Notifications matrix. Each category carries an independent push/email switch
 * on [com.playchess2earn.chess.settings.UserSettings]; this enum is the join key
 * between a concrete [NotificationType] and those switches.
 *
 * Several categories describe features that do not emit notifications yet
 * (tournaments, pairings, stake settlement, …). They exist so the gate is
 * pre-wired: a future [NotificationType] only needs an entry in [category] to
 * start respecting the user's toggle automatically.
 */
enum class NotificationCategory {
    YOUR_MOVE,
    FRIEND_CHALLENGES,
    FRIENDS_SOCIAL,
    TOURNAMENT_STARTING,
    PAIRINGS,
    STAKE_SETTLED,
    DEPOSITS_WITHDRAWALS,
    TRIBUNAL,
}

/**
 * The category whose push/email switches govern this notification type, or
 * `null` when the type is always delivered regardless of preferences.
 *
 * `GAME_ACCEPTED` / `GAME_DECLINED` are intentionally unmapped: they are the
 * outcome of a challenge the recipient themselves sent, not an inbound
 * "friend challenge", so muting that category must not hide them.
 */
val NotificationType.category: NotificationCategory?
    get() = when (this) {
        NotificationType.INVITE_TO_GAME -> NotificationCategory.FRIEND_CHALLENGES

        NotificationType.FRIENDSHIP_REQUESTED,
        NotificationType.FRIENDSHIP_ACCEPTED,
        NotificationType.FRIENDSHIP_REMOVED,
        NotificationType.FRIENDSHIP_DECLINED,
        NotificationType.FOLLOWED -> NotificationCategory.FRIENDS_SOCIAL

        NotificationType.TRIBUNAL_VERDICT,
        NotificationType.TRIBUNAL_CASE_OPENED -> NotificationCategory.TRIBUNAL

        NotificationType.GAME_ACCEPTED,
        NotificationType.GAME_DECLINED -> null
    }

/**
 * Whether the user wants an in-app / device (push) alert for this [category].
 *
 * These live in the `notification` module (not on [UserSettings]) so the
 * settings module stays free of any notification-type dependency — the module
 * edge only ever points notification → settings.
 */
fun UserSettings.pushEnabled(category: NotificationCategory): Boolean = when (category) {
    NotificationCategory.YOUR_MOVE -> notifyYourMovePush
    NotificationCategory.FRIEND_CHALLENGES -> notifyFriendChallengesPush
    NotificationCategory.FRIENDS_SOCIAL -> notifyFriendsSocialPush
    NotificationCategory.TOURNAMENT_STARTING -> notifyTournamentStartingPush
    NotificationCategory.PAIRINGS -> notifyPairingsPush
    NotificationCategory.STAKE_SETTLED -> notifyStakeSettledPush
    NotificationCategory.DEPOSITS_WITHDRAWALS -> notifyDepositsWithdrawalsPush
    NotificationCategory.TRIBUNAL -> notifyTribunalPush
}

/** Whether the user wants an email for this [category]. */
fun UserSettings.emailEnabled(category: NotificationCategory): Boolean = when (category) {
    NotificationCategory.YOUR_MOVE -> notifyYourMoveEmail
    NotificationCategory.FRIEND_CHALLENGES -> notifyFriendChallengesEmail
    NotificationCategory.FRIENDS_SOCIAL -> notifyFriendsSocialEmail
    NotificationCategory.TOURNAMENT_STARTING -> notifyTournamentStartingEmail
    NotificationCategory.PAIRINGS -> notifyPairingsEmail
    NotificationCategory.STAKE_SETTLED -> notifyStakeSettledEmail
    NotificationCategory.DEPOSITS_WITHDRAWALS -> notifyDepositsWithdrawalsEmail
    NotificationCategory.TRIBUNAL -> notifyTribunalEmail
}
